package com.agentic.framework.stream.cancellation;

import com.agentic.framework.core.exec.RetryingListenerLifecycle;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * M6-46：取消广播监听容器容错启动器。
 *
 * <p>修复：RedisMessageListenerContainer 作为 Lifecycle bean 在 Spring 上下文
 * 刷新时同步连接 Redis，Redis 不可用（未启动/网络不通）会直接导致应用启动失败。
 * 本启动器接管启动：容器 bean 设 {@code autoStartup=false}，由本类在后台线程
 * 尝试启动；失败仅 WARN 并按固定间隔重试，Redis 恢复后自动完成订阅。
 * 正确性不依赖广播（权威为 DB + Redis 标记），故广播暂不可用不阻塞应用。</p>
 *
 * <p>CX-H7：启动/重试/停止骨架上提至 {@link RetryingListenerLifecycle}（与 PubSub 监听基类共用），
 * 本类只保留容器动作与成功日志。</p>
 */
@Slf4j
public class ChatCancellationListenerLifecycle extends RetryingListenerLifecycle {

    private static final String POOL_NAME = "stream-chatcancel-pubsub";
    private static final String LOG_TAG = "CancellationPub";

    private final RedisMessageListenerContainer container;

    public ChatCancellationListenerLifecycle(RedisMessageListenerContainer container) {
        this(container, DEFAULT_RETRY_MILLIS);
    }

    ChatCancellationListenerLifecycle(RedisMessageListenerContainer container, long retryMillis) {
        super(POOL_NAME, LOG_TAG, retryMillis);
        this.container = container;
    }

    @Override
    protected void doStart() {
        container.start();
        log.info("[{}] Redis 订阅容器已启动", LOG_TAG);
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
