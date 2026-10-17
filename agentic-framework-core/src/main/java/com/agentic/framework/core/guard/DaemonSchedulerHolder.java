package com.agentic.framework.core.guard;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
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

    /** 共享单线程守护调度器（周期任务复用；任务体必须自行吞异常防静默中断）。 */
    public static ScheduledExecutorService shared() {
        return SHARED;
    }
}
