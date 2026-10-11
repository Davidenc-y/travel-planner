package com.agentic.framework.async.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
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

    /** BD-audit1（P0-⑤）：公开注册入口——调度型/虚拟线程型等非标准池同样纳管（快照按类型分档）。 */
    public static void register(String name, ExecutorService pool) {
        POOLS.put(name, pool);
    }

    /**
     * 只读快照（AdminReliability 看板消费；无池时空表）。
     *
     * @return 每池一行：name/poolSize/active/queueSize/completed
     */
    public static List<Map<String, Object>> snapshot() {
        List<Map<String, Object>> out = new ArrayList<>();
        POOLS.forEach((name, p) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", name);
            if (p instanceof ThreadPoolExecutor tpe) {
                row.put("type", "thread-pool");
                row.put("poolSize", tpe.getPoolSize());
                row.put("active", tpe.getActiveCount());
                row.put("queueSize", tpe.getQueue().size());
                row.put("completed", tpe.getCompletedTaskCount());
            } else if (p instanceof java.util.concurrent.ScheduledThreadPoolExecutor spe) {
                row.put("type", "scheduled");
                row.put("poolSize", spe.getPoolSize());
                row.put("active", spe.getActiveCount());
                row.put("queueSize", spe.getQueue().size());
                row.put("completed", spe.getCompletedTaskCount());
            } else {
                row.put("type", p.getClass().getSimpleName());
            }
            out.add(row);
        });
        return out;
    }

    /** 优雅停机（由 ExecutorRegistryLifecycle 实例 @PreDestroy 调用；shutdown 幂等可重入）。 */
    public static void shutdownAll() {
        POOLS.values().forEach(ExecutorService::shutdown);
    }

    private ExecutorRegistry() {
    }
}
