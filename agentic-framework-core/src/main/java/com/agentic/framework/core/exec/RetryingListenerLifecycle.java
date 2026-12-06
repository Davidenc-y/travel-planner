package com.agentic.framework.core.exec;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.SmartLifecycle;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * CX-H7（J1 #1）：带重试的后台监听生命周期骨架——异步启动 + 固定间隔重试 + 优雅停止 + stop 后可再次 start；
 * 后端不可用不阻塞应用启动。骨架上提自 PubSubListenerLifecycle（CW-K2），与聊天取消广播监听器同构。
 *
 * <p>子类只提供后端动作：{@link #doStart()}（成功返回、失败抛出=触发重试）、{@link #doStop()}
 * （启动失败后的复位与正常停止共用）、{@link #isBackendRunning()}。调度器经 {@link AgenticExecutors} 命名登记，
 * stop 时注销。本类不依赖任何消息中间件。</p>
 */
@Slf4j
public abstract class RetryingListenerLifecycle implements SmartLifecycle, Runnable {

    protected static final long DEFAULT_RETRY_MILLIS = 5_000L;

    private final String poolName;
    private final String logTag;
    private final long retryMillis;
    private volatile ScheduledExecutorService scheduler;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean connected = new AtomicBoolean(false);

    protected RetryingListenerLifecycle(String poolName, String logTag, long retryMillis) {
        this.poolName = poolName;
        this.logTag = logTag;
        this.retryMillis = Math.max(500L, retryMillis);
    }

    /** 启动后端监听；失败抛出（骨架按固定间隔重试，不阻塞应用启动）。 */
    protected abstract void doStart() throws Exception;

    /**
     * 停止后端监听——启动失败后的复位与正常停止共用。复位的意义：后端 start 抛异常时内部运行标志可能已置位
     * 而订阅未建立，须 stop 复位才能安全重试。
     */
    protected abstract void doStop();

    /** 后端当前是否在运行（并入 {@link #isRunning()}）。 */
    protected abstract boolean isBackendRunning();

    private synchronized ScheduledExecutorService ensureScheduler() {
        if (scheduler == null || scheduler.isShutdown()) {
            scheduler = AgenticExecutors.createScheduled(poolName, 1);
        }
        return scheduler;
    }

    @Override
    public void start() {
        if (running.compareAndSet(false, true)) {
            connected.set(false);
            ensureScheduler().execute(this);
        }
    }

    @Override
    public void run() {
        if (!running.get() || connected.get()) {
            return;
        }
        try {
            doStart();
            connected.set(true);
        } catch (Exception e) {
            log.warn("[{}] 监听器启动失败，{}ms 后重试: {}", logTag, retryMillis, e.getMessage());
            try {
                doStop();
            } catch (Exception stopErr) {
                log.warn("[{}] 停止未就绪监听器失败: {}", logTag, stopErr.getMessage());
            }
            ScheduledExecutorService s = this.scheduler;
            if (running.get() && s != null && !s.isShutdown()) {
                s.schedule(this, retryMillis, TimeUnit.MILLISECONDS);
            }
        }
    }

    @Override
    public void stop() {
        running.set(false);
        connected.set(false);
        ScheduledExecutorService s = this.scheduler;
        this.scheduler = null;
        if (s != null) {
            s.shutdownNow();
        }
        ExecutorRegistry.unregister(poolName);
        if (isBackendRunning()) {
            try {
                doStop();
            } catch (Exception e) {
                log.warn("[{}] 停止监听器失败: {}", logTag, e.getMessage());
            }
        }
    }

    @Override
    public boolean isRunning() {
        return running.get() || isBackendRunning();
    }

    @Override
    public boolean isAutoStartup() {
        return true;
    }
}
