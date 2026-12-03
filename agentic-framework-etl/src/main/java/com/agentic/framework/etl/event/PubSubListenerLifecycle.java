package com.agentic.framework.etl.event;

import com.agentic.framework.core.exec.AgenticExecutors;
import com.agentic.framework.core.exec.ExecutorRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.SmartLifecycle;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * CW-K2：Redis Pub/Sub 监听容器容错生命周期模板基类（异步启动 + 固定间隔重试 +
 * 优雅停止 + stop 后可再次 start；Redis 不可用不阻塞应用启动）。
 */
@Slf4j
public abstract class PubSubListenerLifecycle implements SmartLifecycle, Runnable {

    protected static final long DEFAULT_RETRY_MILLIS = 5_000L;

    private final RedisMessageListenerContainer container;
    private final String channel;
    private final String poolName;
    private final String logTag;
    private final long retryMillis;
    private volatile ScheduledExecutorService scheduler;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean connected = new AtomicBoolean(false);

    protected PubSubListenerLifecycle(
            RedisMessageListenerContainer container,
            String channel,
            String poolName,
            String logTag,
            long retryMillis) {
        this.container = container;
        this.channel = channel;
        this.poolName = poolName;
        this.logTag = logTag;
        this.retryMillis = Math.max(500L, retryMillis);
    }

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
            container.start();
            connected.set(true);
            log.info("[{}] Redis 订阅容器已启动（频道 {}）", logTag, channel);
        } catch (Exception e) {
            log.warn("[{}] Redis 订阅容器启动失败，{}ms 后重试: {}", logTag, retryMillis, e.getMessage());
            try {
                container.stop();
            } catch (Exception stopErr) {
                log.warn("[{}] 停止未就绪订阅容器失败: {}", logTag, stopErr.getMessage());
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
        if (container.isRunning()) {
            try {
                container.stop();
            } catch (Exception e) {
                log.warn("[{}] 停止订阅容器失败: {}", logTag, e.getMessage());
            }
        }
    }

    @Override
    public boolean isRunning() {
        return running.get() || container.isRunning();
    }

    @Override
    public boolean isAutoStartup() {
        return true;
    }
}
