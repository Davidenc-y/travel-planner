package com.travel.knowledge.rag.support;

import com.agentic.framework.etl.core.CacheInvalidationContract;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * CM-C1：RAG 查询缓存失效广播监听容器——knowledge 侧镜像 chat-domain
 * {@code CityCorpusInvalidationPubSubConfig} 三件套结构（容器手动 new+显式
 * afterPropertiesSet+SmartLifecycle 异步启动与固定间隔重试，Redis 不可用不阻塞
 * 应用启动；开关关闭时不创建容器）。
 *
 * <p><b>P0㉖ 零新契约</b>：订阅同源频道 {@code {ns}:cache:invalidate}（经
 * {@link CacheInvalidationContract#channelCityCounts} ns 派生，与 chat-domain
 * 订阅者/发布端同引单点方法）；payload {@code {"type":"cityCounts"}}（JSON 单行）。
 * 同一消息双动作语义：city-counts 广播=城市计数与查询结果俱陈旧（ETL 重索引后
 * 同源陈旧面）——chat-domain CityCorpusCache.invalidate + knowledge
 * QueryTtlCache.invalidateAll。</p>
 *
 * <p>E-33/行为可回退：开关 {@code travel.rag.city-corpus-invalidation.enabled} 默认
 * false（与 chat-domain 同键=一开关两动作面；默认关=行为零变化，开启归审计段）。
 * 消息丢失退化为 TTL 过期（60s，与 cache 本体口径一致）。</p>
 */
@Configuration
public class QueryCacheInvalidationPubSubConfig {

    /** BL-3b 同款：订阅频道 ns 派生（与发布端 EtlController/CacheInvalidateEtlChannel 同引 Contract 单点方法）。 */
    static String channelOf(org.springframework.core.env.Environment env) {
        return CacheInvalidationContract.channelCityCounts(
                com.agentic.framework.cache.core.RedisKeyRegistry.resolveNamespace(env));
    }

    @Bean
    @ConditionalOnProperty(prefix = "travel.rag.city-corpus-invalidation",
            name = "enabled", havingValue = "true", matchIfMissing = false)
    public QueryCacheInvalidationListenerLifecycle queryCacheInvalidationListenerLifecycle(
            RedisConnectionFactory connectionFactory,
            QueryCacheInvalidationSubscriber subscriber,
            org.springframework.core.env.Environment environment) throws Exception {
        String channel = channelOf(environment);
        return new QueryCacheInvalidationListenerLifecycle(
                buildContainer(connectionFactory, subscriber, channel), channel);
    }

    RedisMessageListenerContainer buildContainer(
            RedisConnectionFactory connectionFactory,
            QueryCacheInvalidationSubscriber subscriber,
            String channel) throws Exception {
        RedisMessageListenerContainer container = createContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(subscriber, new ChannelTopic(channel));
        container.afterPropertiesSet();
        return container;
    }

    /** 容器创建钩子（测试可覆写以断言 afterPropertiesSet 已调用，chat-domain 同款）。 */
    RedisMessageListenerContainer createContainer() {
        return new RedisMessageListenerContainer();
    }
}
