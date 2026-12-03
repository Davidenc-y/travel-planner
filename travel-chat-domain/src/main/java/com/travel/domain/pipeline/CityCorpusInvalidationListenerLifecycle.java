package com.travel.domain.pipeline;

import com.agentic.framework.etl.core.CacheInvalidationContract;
import com.agentic.framework.etl.event.PubSubListenerLifecycle;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * AP-B2 / CW-K2：city-counts 失效广播监听容器容错启动器（继承框架 {@link PubSubListenerLifecycle}）。
 */
public class CityCorpusInvalidationListenerLifecycle extends PubSubListenerLifecycle {

    private static final String POOL_NAME = "chatdomain-citycorpus-pubsub";
    private static final String LOG_TAG = "CacheInvalidationPub";

    /** BL-3b：channel 由 PubSubConfig 经 Contract ns 派生传入（仅日志消费）。 */
    public CityCorpusInvalidationListenerLifecycle(RedisMessageListenerContainer container, String channel) {
        super(container, channel, POOL_NAME, LOG_TAG, DEFAULT_RETRY_MILLIS);
    }

    /** 测试通道：retryMillis 显式；channel 兜底=BL-3a 前等价锚（travel 推导值）。 */
    CityCorpusInvalidationListenerLifecycle(RedisMessageListenerContainer container, long retryMillis) {
        super(container, CacheInvalidationContract.channelFor("travel"), POOL_NAME, LOG_TAG, retryMillis);
    }
}
