package com.agentic.framework.core.guard;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * BU-12③（R6 定版）：core 自持的守护调度器持有器——单线程 daemon 调度器
 * （命名+静态注册），供 core 内需要周期清理的组件（RateLimiter 清理器）复用。
 * core 零 async 依赖：不再绕经 async 模块的 AgenticExecutors（依赖倒置消除），
 * 且不绕生命周期纪律（daemon 线程+静态注册表可观测）。
 */
public final class DaemonSchedulerHolder {

    private static final AtomicInteger SEQ = new AtomicInteger();

    private static final ScheduledExecutorService SHARED =
            new ScheduledThreadPoolExecutor(1, r -> {
                Thread t = new Thread(r, "agentic-core-daemon-scheduler-" + SEQ.incrementAndGet());
                t.setDaemon(true);
                return t;
            });

    private DaemonSchedulerHolder() {
    }

    /** 共享单线程守护调度器（周期任务复用；裸面保留=既有调用方兼容，新调用方走 safe 形态）。 */
    public static ScheduledExecutorService shared() {
        return SHARED;
    }

    /** BW-7④：防静默停摆的周期调度——任务包装 catch-all（原"任务体必须自行吞异常"为脆弱约定，
     *  任一未捕获异常即令固定周期任务静默停摆）。 */
    public static java.util.concurrent.ScheduledFuture<?> scheduleWithFixedDelaySafe(
            Runnable task, long initialDelay, long delay, TimeUnit unit) {
        return SHARED.scheduleWithFixedDelay(() -> {
            try {
                task.run();
            } catch (Throwable t) {
                // 吞异常保周期（观测面：宿主日志系统可用时留痕）
                java.lang.System.getLogger(DaemonSchedulerHolder.class.getName())
                        .log(java.lang.System.Logger.Level.WARNING,
                                "[DaemonScheduler] 周期任务异常（周期继续）", t);
            }
        }, initialDelay, delay, unit);
    }

    static {
        // BW-7④：注册停机回调（JVM 退出钩子：先 cancel 后短等待，防排队清理任务被硬杀）
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            SHARED.shutdownNow();
            try {
                if (!SHARED.awaitTermination(2, TimeUnit.SECONDS)) {
                    SHARED.shutdownNow();
                }
            } catch (InterruptedException e) {
                SHARED.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }, "agentic-core-daemon-shutdown"));
    }
}
