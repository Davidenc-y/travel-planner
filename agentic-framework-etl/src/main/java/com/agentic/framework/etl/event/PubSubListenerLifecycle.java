package com.agentic.framework.etl.event;

import com.agentic.framework.core.exec.RetryingListenerLifecycle;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * CW-K2：Redis Pub/Sub 监听容器容错生命周期模板基类（异步启动 + 固定间隔重试 +
 * 优雅停止 + stop 后可再次 start；Redis 不可用不阻塞应用启动）。
 *
 * <p>CX-H7：启动/重试/停止骨架上提至 {@link RetryingListenerLifecycle}（与聊天取消广播监听器共用），
 * 本类只保留容器动作与成功日志。</p>
 */
@Slf4j
public abstract class PubSubListenerLifecycle extends RetryingListenerLifecycle {

    private final RedisMessageListenerContainer container;
    private final String channel;
    private final String logTag;

    protected PubSubListenerLifecycle(
            RedisMessageListenerContainer container,
            String channel,
            String poolName,
            String logTag,
            long retryMillis) {
        super(poolName, logTag, retryMillis);
        this.container = container;
        this.channel = channel;
        this.logTag = logTag;
    }

    @Override
    protected void doStart() {
        container.start();
        log.info("[{}] Redis 订阅容器已启动（频道 {}）", logTag, channel);
    }

    @Override
    protected void doStop() {
        container.stop();
    }

    @Override
    protected boolean isBackendRunning() {
        return container.isRunning();
    }
}
