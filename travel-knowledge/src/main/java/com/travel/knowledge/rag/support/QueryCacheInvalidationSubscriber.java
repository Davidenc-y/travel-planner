package com.travel.knowledge.rag.support;

import com.agentic.framework.rag.core.RetrievedDoc;
import com.agentic.framework.rag.support.cache.QueryTtlCache;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * CM-C1：RAG 查询缓存失效广播订阅者（knowledge 侧镜像 chat-domain
 * CityCorpusInvalidationSubscriber 形态）。
 *
 * <p>收到 {@code {"type":"cityCounts"}} 即调用 {@link QueryTtlCache#invalidateAll()}
 * 清空本实例查询缓存（cityCounts payload 即触发——ETL 重索引后城市计数与查询结果
 * 俱陈旧，同一消息双动作语义正确）；无关 type 仅 debug 忽略（同一频道多事件类型的
 * 向前兼容面）；非法 payload WARN 不抛（fail-open，chat-domain 同款纪律）。</p>
 *
 * <p>消息丢失退化为 TTL 过期（与 cache 本体 60s 口径一致）。</p>
 */
@Component
public class QueryCacheInvalidationSubscriber implements MessageListener {

    // CV-H6①：失效订阅逻辑上收框架通用件（类型/处理器参数化委托面）
    private final com.agentic.framework.cache.pubsub.CacheInvalidationSubscriber delegate;

    public QueryCacheInvalidationSubscriber(QueryTtlCache<? extends RetrievedDoc> cache,
                                            ObjectMapper objectMapper) {
        this.delegate = new com.agentic.framework.cache.pubsub.CacheInvalidationSubscriber(
                objectMapper, "cityCounts", cache::invalidateAll, "QueryCacheInvalidationSub");
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        delegate.onMessage(message, pattern);
    }
}
