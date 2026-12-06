package com.agentic.framework.core.exec;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * BD-3：命名线程池构建器（显式命名+CallerRuns 防丢的工厂化封装）。
 *
 * <p>统一命名前缀=agentic-&lt;name&gt;-N；缺省 CallerRunsPolicy 防任务丢失（业界通行防丢策略）。
 * 构建即经 {@link ExecutorRegistry#register} 入注册表（观测+优雅停机）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public final class AgenticExecutors {

    private static final AtomicInteger COUNTER = new AtomicInteger();

    /**
     * 构建命名池并注册。
     *
     * @param name    业务名（线程名前缀 agentic-&lt;name&gt;-N；注册表键须唯一）
     * @param core    核心线程数
     * @param max     最大线程数
     * @param queue   有界队列容量
     * @param handler 拒绝策略（null=CallerRunsPolicy）
     * @return 已注册的池
     */
    public static ThreadPoolExecutor create(String name, int core, int max, int queue,
                                            RejectedExecutionHandler handler) {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(core, max, 60, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(queue),
                r -> {
                    Thread t = new Thread(r, "agentic-" + name + "-" + COUNTER.incrementAndGet());
                    t.setDaemon(false);
                    return t;
                },
                handler != null ? handler : new ThreadPoolExecutor.CallerRunsPolicy());
        ExecutorRegistry.register(name, pool);
        return pool;
    }

    /**
     * BD-audit1（P0-⑤）：调度型池（scheduleWithFixedDelay 等场景）。
     * 守护线程=后台刷新器语义（原迁移点 AgentTraceCollector 同款）；命名 agentic-&lt;name&gt;-N；注册纳管。
     */
    public static ScheduledThreadPoolExecutor createScheduled(String name, int core) {
        ScheduledThreadPoolExecutor pool = new ScheduledThreadPoolExecutor(core, r -> {
            Thread t = new Thread(r, "agentic-" + name + "-" + COUNTER.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
        ExecutorRegistry.register(name, pool);
        return pool;
    }

    /**
     * BD-audit1（P0-⑤）：虚拟线程每任务一执行器（语义=Executors.newVirtualThreadPerTaskExecutor，
     * 零迁移语义变更；虚拟线程恒守护线程）。命名 factory 便于日志辨识；注册纳管（快照 type 档）。
     */
    public static ExecutorService createVirtual(String name) {
        ExecutorService pool = Executors.newThreadPerTaskExecutor(
                Thread.ofVirtual().name("agentic-" + name + "-").factory());
        ExecutorRegistry.register(name, pool);
        return pool;
    }

    /**
     * CX-H6：按名共享的虚拟线程执行器——同一 JVM 内同名复用；被 {@link ExecutorRegistry#shutdownAll()}
     * 关停后（上下文收尾、同一 JVM 内多上下文）按需重建。调用方每次取用即可，不持有跨上下文生命周期的执行器引用
     * （替代 {@code ForkJoinPool.commonPool()} 与无执行器的 {@code CompletableFuture.*Async}：公共池不可观测、
     * 不受纳管、无关任务互相挤占）。
     *
     * @param name 执行器名（线程名形态 {@code agentic-<name>-N}；注册表键须唯一）
     * @return 当前可用的执行器
     */
    public static ExecutorService sharedVirtual(String name) {
        ExecutorService pool = SHARED.get(name);
        if (pool != null && !pool.isShutdown()) {
            return pool;
        }
        synchronized (SHARED) {
            pool = SHARED.get(name);
            if (pool == null || pool.isShutdown()) {
                pool = createVirtual(name);
                SHARED.put(name, pool);
            }
            return pool;
        }
    }

    private static final java.util.concurrent.ConcurrentMap<String, ExecutorService> SHARED =
            new java.util.concurrent.ConcurrentHashMap<>();

    private AgenticExecutors() {
    }
}
