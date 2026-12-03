package com.agentic.framework.core.exec;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * BD-3：线程池注册表（进程内，单 JVM 匹配静态形态）——指标快照+优雅停机。
 *
 * <p>修订 2026-10-06 四问复审：静态方法不承载 @PreDestroy（JSR-250 不支持静态回调，永不触发），
 * 停机统一由 {@link ExecutorRegistryLifecycle} 实例回调承接。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public final class ExecutorRegistry {

    private static final Map<String, ExecutorService> POOLS = new ConcurrentHashMap<>();

    /** BD-audit1 / CW-H4：公开注册入口——重名替换时先关闭旧池再登记 + WARN，防止旧池泄漏成孤儿。 */
    public static void register(String name, ExecutorService pool) {
        if (name == null || pool == null) {
            return;
        }
        ExecutorService prev = POOLS.put(name, pool);
        if (prev != null && prev != pool && !prev.isShutdown()) {
            org.slf4j.LoggerFactory.getLogger(ExecutorRegistry.class)
                    .warn("[ExecutorRegistry] 重名注册替换并关闭旧池: name={}", name);
            prev.shutdown();
        }
    }

    /** BW-5①：注销（生命周期收口配套；null 容忍）。 */
    public static void unregister(String name) {
        if (name != null) {
            POOLS.remove(name);
        }
    }

    /**
     * 只读快照（AdminReliability 看板消费；无池时空表）。BP-5：行对象化——
     * {@link PoolSnapshot} 组件与原 Map 键逐字对齐；非标准池指标组件 null
     * （R3"null 键缺失容忍"条款+兼容矩阵披露面）。
     *
     * @return 每池一行：name/poolSize/active/queueSize/completed
     */
    public static List<PoolSnapshot> snapshot() {
        List<PoolSnapshot> out = new ArrayList<>();
        POOLS.forEach((name, p) -> {
            if (p instanceof ThreadPoolExecutor tpe) {
                out.add(new PoolSnapshot(name, "thread-pool", tpe.getPoolSize(),
                        tpe.getActiveCount(), tpe.getQueue().size(), tpe.getCompletedTaskCount()));
            } else if (p instanceof java.util.concurrent.ScheduledThreadPoolExecutor spe) {
                out.add(new PoolSnapshot(name, "scheduled", spe.getPoolSize(),
                        spe.getActiveCount(), spe.getQueue().size(), spe.getCompletedTaskCount()));
            } else {
                out.add(new PoolSnapshot(name, p.getClass().getSimpleName(), null, null, null, null));
            }
        });
        return out;
    }

    /** 优雅停机（由 ExecutorRegistryLifecycle 实例 @PreDestroy 调用；shutdown 幂等可重入）。
     *  BW-5①：shutdown 后每池 awaitTermination(5s)，超时 shutdownNow（原仅 shutdown 不等待=
     *  停机期排队任务静默丢弃）。 */
    public static void shutdownAll() {
        POOLS.values().forEach(ExecutorService::shutdown);
        POOLS.values().forEach(p -> {
            try {
                if (!p.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS)) {
                    p.shutdownNow();
                }
            } catch (InterruptedException e) {
                p.shutdownNow();
                Thread.currentThread().interrupt();
            }
        });
    }

    private ExecutorRegistry() {
    }
}
