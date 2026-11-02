package com.agentic.framework.etl.event;

import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.HashMap;
import java.util.Map;

/**
 * writeback 死信队列读写小类（CA-4c③：达限死信从日志升格入队——Redis Stream
 * {@link #dlqKey} XADD+XLEN 观测；Rabbit 通道 DLX 已队列化零改）。
 *
 * <p>键域：主流键 {@code {ns}:eventbus:writeback}（CJ-C1 中立化，原 {ns}:chat:writeback）的
 * 死信伴生键 {@code :dlq}（与消费者/发布器同源键域派生——ns=travel 时与
 * BusinessRedisKeyCatalog 的 {@code {ns}:eventbus:writeback:dlq} 登记行同值）。
 * 运维面：XLEN 观测积压，人工重放读回字段面（eventId/sessionId/itineraryId/content/reason/ts）。</p>
 */
@Slf4j
public class WritebackDlqStore {

    /** 死信 Stream 键（CG-D2/E-96：主流键同源派生 :dlq 伴生键——ns=travel 时与
     * BusinessRedisKeyCatalog {ns}:eventbus:writeback:dlq 登记行同值；CJ-C1 键名随主流键中立化）。 */
    private final String dlqKey;

    private final StringRedisTemplate redisTemplate;

    public WritebackDlqStore(StringRedisTemplate redisTemplate,
            org.springframework.core.env.Environment env) {
        this.redisTemplate = redisTemplate;
        this.dlqKey = RedisStreamEventBus.streamKeyOf(env) + ":dlq";
    }

    /** 死信键读取口（观测/重放面单源） */
    public String dlqKey() {
        return dlqKey;
    }

    /**
     * 死信入队（XADD；失败仅 warn 不抛——死信通道不得反噬消费主链）。
     * CJ-C2：信封泛化——框架只承载 eventId/reason/ts 观测键，业务载荷经 payload 透传
     * （信封 schema 由宿主定义；业务字段名现值不变=Redis hash 读写兼容，组装点迁业务侧
     * WritebackEventFields）。
     *
     * @return true=入队成功
     */
    public boolean enqueue(String eventId, String reason, Map<String, String> payload) {
        try {
            Map<String, String> fields = new HashMap<>(8 + (payload == null ? 0 : payload.size()));
            fields.put("eventId", eventId == null ? "" : eventId);
            fields.put("reason", reason == null ? "" : reason);
            if (payload != null) {
                fields.putAll(payload);
            }
            fields.put("ts", String.valueOf(System.currentTimeMillis()));
            // CB-1b/R1-3：XADD 增 MAXLEN~10000 近似上限（防同因重投循环灌爆；行为披露：超限裁最旧，
            // 与主流发布器 RedisStreamEventBus R4-1 同形）
            redisTemplate.opsForStream().add(
                    org.springframework.data.redis.connection.stream.StreamRecords.newRecord()
                            .in(dlqKey).ofMap(fields),
                    org.springframework.data.redis.connection.RedisStreamCommands.XAddOptions
                            .maxlen(10_000L).approximateTrimming(true));
            log.warn("[WritebackDLQ] 死信已入队: key={}, eventId={}, reason={}", dlqKey, eventId, reason);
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
            Long size = redisTemplate.opsForStream().size(dlqKey);
            return size == null ? -1 : size;
        } catch (Exception e) {
            return -1;
        }
    }
}
