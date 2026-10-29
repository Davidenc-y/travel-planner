package com.agentic.framework.stream.cancellation.registry;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import com.agentic.framework.stream.cancellation.TurnCancellation;

import com.agentic.framework.async.core.AgenticExecutors;
import com.agentic.framework.stream.config.AgenticStreamProperties;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * P-BJ1（BJ-5）：取消登记表 TTL 定时清扫器（R8：调度线程经 AgenticExecutors.createScheduled，
 * E-87 合规；守护线程=后台清扫语义）。
 *
 * <p>键 agentic.stream.cancellation.ttl（缺省 600s）/sweep-interval（缺省 60s）均有代码缺省值；
 * ttl 设极大值即恢复无界旧行为（回退开关）。惰性触发通道=registry.sweep(ttl) 公开方法
 * （测试/其他组件可直调），本类负责周期驱动。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Component
public class TurnCancellationSweeper implements SmartLifecycle, DisposableBean {

    private final TurnCancellationRegistry registry;
    private final AgenticStreamProperties properties;

    private volatile boolean running;
    private volatile ScheduledFuture<?> future;
    private volatile ScheduledExecutorService scheduler;

    public TurnCancellationSweeper(TurnCancellationRegistry registry, AgenticStreamProperties properties) {
        this.registry = registry;
        this.properties = properties;
    }

    @Override
    public void start() {
        long intervalSeconds = Math.max(1, properties.getCancellation().getSweepInterval());
        scheduler = AgenticExecutors.createScheduled("stream-cancellation-sweep", 1);
        future = scheduler.scheduleWithFixedDelay(this::sweepOnce,
                intervalSeconds, intervalSeconds, TimeUnit.SECONDS);
        running = true;
    }

    @Override
    public void stop() {
        running = false;
        if (future != null) {
            future.cancel(false);
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public void destroy() {
        if (scheduler != null) {
            scheduler.shutdown();
        }
    }

    void sweepOnce() {
        long ttlMillis = Math.max(1, properties.getCancellation().getTtl()) * 1000L;
        registry.sweep(ttlMillis);
    }
}
