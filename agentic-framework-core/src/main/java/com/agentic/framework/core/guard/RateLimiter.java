package com.agentic.framework.core.guard;

import lombok.extern.slf4j.Slf4j;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * BW-6③：滑动窗口限流器（决策点③；原 F90 固定分钟窗口）。
 *
 * <p>按 key（如 userId:接口）在<b>任意滑动 60s 窗口</b>内允许 perMinute 次：
 * 每 key 维护窗口内许可时间戳队列，超阈拒绝（原固定窗口在分钟边界处可突发
 * 至多 2N 次，滑动窗口收敛为任意 60s ≤N）。线程安全（per-key 队列锁）、
 * 无外部依赖，供 planning/knowledge/crawl 复用，未来可替换为 Guava/Redis
 * 分布式实现（接口不变）。close() 兼容面不变（共享守护调度器，no-op）。</p>
 */
@Slf4j
public class RateLimiter {

    private static final long WINDOW_MS = 60_000L;
    /** M3-8/P2-17：key 数超阈值时快速清理过期 key，防内存泄漏 */
    private static final int SWEEP_THRESHOLD = 4096;

    private final int perMinute;
    private final ConcurrentMap<String, java.util.ArrayDeque<Long>> windows = new ConcurrentHashMap<>();
    // M6-55/T3：定时清理守护线程（每分钟移除过期队列），防长期运行 key 空间无界增长
    private final ScheduledExecutorService cleaner =
            DaemonSchedulerHolder.shared();

    /** BW-7④：清理任务经防静默停摆形态调度（scheduleWithFixedDelaySafe；
     *  原裱约定="任务体必须自行吞异常"为脆弱点；BW-6 重写时调度行曾遗失——本轮同轮修复）。 */
    private void startCleaner() {
        DaemonSchedulerHolder.scheduleWithFixedDelaySafe(this::cleanupExpired,
                60, 60, TimeUnit.SECONDS);
    }

    public RateLimiter(int perMinute) {
        this.perMinute = Math.max(1, perMinute);
        startCleaner();
    }

    /**
     * 尝试获取一次许可（滑动窗口语义：任意 60s 内 ≤perMinute）。
     *
     * @return true=放行；false=超限
     */
    public boolean tryAcquire(String key) {
        long now = System.currentTimeMillis();
        java.util.ArrayDeque<Long> q = windows.computeIfAbsent(key, k -> new java.util.ArrayDeque<>());
        synchronized (q) {
            evictExpired(q, now);
            if (q.size() >= perMinute) {
                return false;
            }
            q.addLast(now);
        }
        if (windows.size() > SWEEP_THRESHOLD) {
            cleanupExpired(now);
        }
        return true;
    }

    /** M6-55/T3：移除全部过期队列空尽的 key（供定时任务与测试调用）。 */
    void cleanupExpired(long now) {
        windows.entrySet().removeIf(e -> {
            synchronized (e.getValue()) {
                evictExpired(e.getValue(), now);
                return e.getValue().isEmpty();
            }
        });
    }

    /** M6-55/T3：移除所有过期队列空尽的 key（cleaner 无参入口）。 */
    void cleanupExpired() {
        cleanupExpired(System.currentTimeMillis());
    }

    /** 队头出窗（时间戳有序，FIFO 队列单调淘汰）。 */
    private static void evictExpired(java.util.ArrayDeque<Long> q, long now) {
        while (!q.isEmpty() && now - q.peekFirst() >= WINDOW_MS) {
            q.pollFirst();
        }
    }

    /** 释放清理线程（应用关闭时调用；不调用也无碍，daemon 线程随 JVM 退出）。 */
    /**
     * API 兼容面（既有 try-finally 调用点保留）——调度器为 Holder 共享守护
     * （应用生命周期），无独立释放面，本方法不再 shutdown（防共享池误杀）。
     */
    public void close() {
        // no-op：共享守护调度器由 DaemonSchedulerHolder 持有至应用退出
    }

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(RateLimiter.class);
}
