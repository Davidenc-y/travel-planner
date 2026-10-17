package com.agentic.framework.core.guard;

import lombok.extern.slf4j.Slf4j;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 简单固定窗口限流器（F90 自宿主业务侧下沉入框架，F110-B）。
 *
 * <p>按 key（如 userId:接口）在每分钟窗口内允许 perMinute 次；窗口滑动后重置。
 * 线程安全、无外部依赖，供 planning/knowledge/crawl 复用，未来可替换为
 * Guava/RateLimiter 或 Redis 分布式实现（接口不变）。</p>
 */
@Slf4j
public class RateLimiter {

    private final int perMinute;
    private final ConcurrentMap<String, Window> windows = new ConcurrentHashMap<>();
    // M6-55/T3：定时清理守护线程（每分钟移除非当前分钟窗口），
    // 防止长期运行 key 空间无界增长（阈值快速路径仍保留）
    private final ScheduledExecutorService cleaner =
            DaemonSchedulerHolder.shared();

    public RateLimiter(int perMinute) {
        this.perMinute = Math.max(1, perMinute);
        cleaner.scheduleWithFixedDelay(this::cleanupExpired,
                60, 60, TimeUnit.SECONDS);
    }

    /**
     * 尝试获取一次许可。
     *
     * @return true=放行；false=超限
     */
    public boolean tryAcquire(String key) {
        long now = System.currentTimeMillis();
        long minute = now / 60_000L;
        Window w = windows.compute(key, (k, old) -> {
            if (old == null || old.minute != minute) {
                return new Window(minute, new AtomicInteger(0));
            }
            return old;
        });
        // M3-8/P2-17：窗口数超过阈值时清理过期窗口，防内存泄漏
        if (windows.size() > 4096) {
            windows.entrySet().removeIf(e -> e.getValue().minute() != minute);
        }
        int count = w.count.incrementAndGet();
        return count <= perMinute;
    }

    /** M6-55/T3：移除所有非当前分钟的过期窗口（供定时任务与测试调用）。 */
    void cleanupExpired() {
        cleanupExpired(System.currentTimeMillis());
    }

    void cleanupExpired(long now) {
        long minute = now / 60_000L;
        windows.entrySet().removeIf(e -> e.getValue().minute() != minute);
    }

    /** 释放清理线程（应用关闭时调用；不调用也无碍，daemon 线程随 JVM 退出）。 */
    /**
     * API 兼容面（既有 try-finally 调用点保留）——调度器为 Holder 共享守护
     * （应用生命周期），无独立释放面，本方法不再 shutdown（防共享池误杀）。
     */
    public void close() {
        // no-op：共享守护调度器由 DaemonSchedulerHolder 持有至应用退出
    }

    /** 当前窗口计数（观测用） */

    private record Window(long minute, AtomicInteger count) {
    }
}
