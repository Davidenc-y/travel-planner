package com.travel.knowledge.rag.support;

import com.agentic.framework.etl.core.CacheInvalidationContract;
import com.agentic.framework.etl.event.PubSubListenerLifecycle;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * CM-C1 / CW-K2：RAG 查询缓存失效广播监听容器容错启动器（继承框架 {@link PubSubListenerLifecycle}）。
 */
public class QueryCacheInvalidationListenerLifecycle extends PubSubListenerLifecycle {

    private static final String POOL_NAME = "knowledge-querycache-pubsub";
    private static final String LOG_TAG = "QueryCacheInvalidationPub";

    /** channel 由 PubSubConfig 经 Contract ns 派生传入（仅日志消费）。 */
    public QueryCacheInvalidationListenerLifecycle(RedisMessageListenerContainer container, String channel) {
        super(container, channel, POOL_NAME, LOG_TAG, DEFAULT_RETRY_MILLIS);
    }

    /** 测试通道：retryMillis 显式。 */
    QueryCacheInvalidationListenerLifecycle(RedisMessageListenerContainer container, long retryMillis) {
        super(container, CacheInvalidationContract.channelFor("travel"), POOL_NAME, LOG_TAG, retryMillis);
    }
}
