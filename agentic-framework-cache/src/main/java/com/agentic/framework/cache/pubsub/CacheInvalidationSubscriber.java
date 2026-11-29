package com.agentic.framework.cache.pubsub;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;

import java.util.Map;

/**
 * CV-H6①：缓存失效广播订阅通用件（框架收口——原 chat-domain/knowledge 两份同体
 * Subscriber 参数化上收；频道与处理器由业务 bean 提供）。
 *
 * <p>纪律：非法 payload WARN 不抛 fail-open（TurnCancellationSubscriber 同款）；
 * 无关 type 仅 debug 忽略（同一频道多事件类型向前兼容面）。</p>
 */
@Slf4j
public class CacheInvalidationSubscriber implements MessageListener {

    private final ObjectMapper objectMapper;
    private final String expectedType;
    private final Runnable invalidationAction;
    private final String logTag;

    public CacheInvalidationSubscriber(ObjectMapper objectMapper, String expectedType,
                                       Runnable invalidationAction, String logTag) {
        this.objectMapper = objectMapper;
        this.expectedType = expectedType;
        this.invalidationAction = invalidationAction;
        this.logTag = logTag;
    }

    @Override
    @SuppressWarnings("unchecked")
    public void onMessage(Message message, byte[] pattern) {
        if (message == null || message.getBody() == null) {
            return;
        }
        try {
            Map<String, Object> payload = objectMapper.readValue(message.getBody(), Map.class);
            Object type = payload == null ? null : payload.get("type");
            if (expectedType.equals(type)) {
                invalidationAction.run();
                log.info("[{}] 失效广播已消费（type={}）", logTag, expectedType);
            } else {
                log.debug("[{}] 无关 type={} 忽略", logTag, type);
            }
        } catch (Exception e) {
            log.warn("[{}] 忽略非法失效广播: {}", logTag, e.getMessage());
        }
    }
}
