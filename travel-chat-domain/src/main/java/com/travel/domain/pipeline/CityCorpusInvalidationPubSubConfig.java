package com.travel.domain.pipeline;

import com.agentic.framework.etl.core.CacheInvalidationContract;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * AP-B2（GP-5）：city-counts 缓存失效广播监听容器——{@code ChatCancellationPubSubConfig}
 * 生命周期同款先例（容器手动 new+显式 afterPropertiesSet+SmartLifecycle 异步启动与
 * 固定间隔重试，Redis 不可用不阻塞应用启动；开关关闭时不创建容器）。
 *
 * <p><b>P0㉗ 契约冻结（方案 §〇 单源）</b>：频道 {@code travel:cache:invalidate}、
 * payload {@code {"type":"cityCounts"}}（JSON 单行）——BL-1a（R9 双端同源）起频道常量改引
 * etl {@code CacheInvalidationContract.CHANNEL_CITY_COUNTS} 单源（业务→框架契约类方向合法，
 * 消双源漂移；payload type 值仍逐字冻结），BL-3 频道 ns 化时双端同引翻转（双端等价实测留闸门）。</p>
 *
 * <p>E-33/行为可回退：开关 {@code travel.rag.city-corpus-invalidation.enabled} 默认
 * false（键在码零 yml，方案未点名键按铁律 7 补默认关——默认关=行为零变化，开启归
 * 审计窗 AP-5 合线实测）。</p>
 */
@Configuration
public class CityCorpusInvalidationPubSubConfig {

    /**
     * @deprecated BL-3b 起频道经 {@code CacheInvalidationContract.channelCityCounts(ns)} 派生
     *             （发布/订阅双端同源调用）；保留=BL-3a 前字面量等价锚。
     */
    @Deprecated
    public static final String CHANNEL_CACHE_INVALIDATE = CacheInvalidationContract.CHANNEL_CITY_COUNTS;

    /** BL-3b（R9 双端同源）：订阅频道 ns 派生（与发布端 EtlController 同引 Contract 单点方法）。 */
    static String channelOf(org.springframework.core.env.Environment env) {
        return CacheInvalidationContract.channelCityCounts(
                com.agentic.framework.cache.core.RedisKeyRegistry.resolveNamespace(env));
    }

    /** AP-5 契约：city-counts 失效事件 type 值（逐字，payload JSON 单行 {"type":"cityCounts"}；P0㉗）。 */
    public static final String TYPE_CITY_COUNTS = "cityCounts";

    @Bean
    @ConditionalOnProperty(prefix = "travel.rag.city-corpus-invalidation",
            name = "enabled", havingValue = "true", matchIfMissing = false)
    public CityCorpusInvalidationListenerLifecycle cityCorpusInvalidationListenerLifecycle(
            RedisConnectionFactory connectionFactory,
            CityCorpusInvalidationSubscriber subscriber,
            org.springframework.core.env.Environment environment) throws Exception {
        String channel = channelOf(environment);
        return new CityCorpusInvalidationListenerLifecycle(
                buildContainer(connectionFactory, subscriber, channel), channel);
    }

    RedisMessageListenerContainer buildContainer(
            RedisConnectionFactory connectionFactory,
            CityCorpusInvalidationSubscriber subscriber,
            String channel) throws Exception {
        RedisMessageListenerContainer container = createContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(subscriber, new ChannelTopic(channel));
        container.afterPropertiesSet();
        return container;
    }

    /** 容器创建钩子（测试可覆写以断言 afterPropertiesSet 已调用，取消先例同款）。 */
    RedisMessageListenerContainer createContainer() {
        return new RedisMessageListenerContainer();
    }
}
