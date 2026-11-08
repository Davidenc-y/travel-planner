package com.travel.knowledge.rag.support;

import com.agentic.framework.rag.core.RetrievedDoc;
import com.agentic.framework.rag.support.cache.QueryTtlCache;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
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
@Slf4j
@Component
@RequiredArgsConstructor
public class QueryCacheInvalidationSubscriber implements MessageListener {

    private final QueryTtlCache<? extends RetrievedDoc> cache;
    private final ObjectMapper objectMapper;

    @Override
    @SuppressWarnings("unchecked")
    public void onMessage(Message message, byte[] pattern) {
        if (message == null || message.getBody() == null) {
            return;
        }
        try {
            Map<String, Object> payload = objectMapper.readValue(message.getBody(), Map.class);
            Object type = payload == null ? null : payload.get("type");
            if ("cityCounts".equals(type)) {
                cache.invalidateAll();
                log.info("[QueryCacheInvalidationSub] city-counts 失效广播已消费（查询缓存全量失效）");
            } else {
                log.debug("[QueryCacheInvalidationSub] 无关 type={} 忽略", type);
            }
        } catch (Exception e) {
            log.warn("[QueryCacheInvalidationSub] 忽略非法失效广播: {}", e.getMessage());
        }
    }
}
