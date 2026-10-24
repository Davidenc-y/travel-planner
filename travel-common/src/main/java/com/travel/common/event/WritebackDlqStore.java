package com.travel.common.event;

import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * writeback 死信队列读写小类（CA-4c③：达限死信从日志升格入队——Redis Stream
 * {@link #DLQ_KEY} XADD+XLEN 观测；Rabbit 通道 DLX 已队列化零改）。
 *
 * <p>键域：主流键 {@code travel:chat:writeback} 的死信伴生键 {@code :dlq}
 * （与消费者/发布器同源字面键域派生——ns=travel 时与 BusinessRedisKeyCatalog 的
 * {@code {ns}:chat:writeback:dlq} 登记行同值）。运维面：XLEN 观测积压，人工重放
 * 读回字段面（eventId/sessionId/itineraryId/content/reason/ts）。</p>
 */
@Slf4j
@Component
public class WritebackDlqStore {

    /** 死信 Stream 键（与 {@link RedisStreamEventBus#DEFAULT_STREAM_KEY} 同源字面域
     * 派生 :dlq 伴生键；登记面=BusinessRedisKeyCatalog {ns}:chat:writeback:dlq——
     * ns=travel 时同值。common 侧零 planning 反向依赖，字面与主流键同形派生）。 */
    public static final String DLQ_KEY = RedisStreamEventBus.DEFAULT_STREAM_KEY + ":dlq";

    private final StringRedisTemplate redisTemplate;

    public WritebackDlqStore(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /**
     * 死信入队（XADD；失败仅 warn 不抛——死信通道不得反噬消费主链）。
     *
     * @return true=入队成功
     */
    public boolean enqueue(String eventId, String reason, String sessionId,
                           String itineraryId, String content) {
        try {
            Map<String, String> fields = new HashMap<>(8);
            fields.put("eventId", eventId == null ? "" : eventId);
            fields.put("reason", reason == null ? "" : reason);
            fields.put("sessionId", sessionId == null ? "" : sessionId);
            fields.put("itineraryId", itineraryId == null ? "" : itineraryId);
            fields.put("content", content == null ? "" : content);
            fields.put("ts", String.valueOf(System.currentTimeMillis()));
            redisTemplate.opsForStream().add(DLQ_KEY, fields);
            log.warn("[WritebackDLQ] 死信已入队: key={}, eventId={}, reason={}", DLQ_KEY, eventId, reason);
            return true;
        } catch (Exception e) {
            log.error("[WritebackDLQ] 死信入队失败（保留日志处置面）: eventId={}, error={}",
                    eventId, e.getMessage());
            return false;
        }
    }

    /** 死信积压观测（XLEN；查询失败返回 -1=未知态）。 */
    public long length() {
        try {
            Long size = redisTemplate.opsForStream().size(DLQ_KEY);
            return size == null ? -1 : size;
        } catch (Exception e) {
            return -1;
        }
    }
}
