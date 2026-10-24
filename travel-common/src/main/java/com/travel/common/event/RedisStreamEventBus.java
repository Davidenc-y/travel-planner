package com.travel.common.event;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;
import com.travel.common.util.JsonUtils;

/**
 * Y-3a：EventBusPort 的 Redis Stream 等价实现（writeback 试点）。
 *
 * <p>现有 writeback Stream 语义<b>逐字包裹</b>：XADD 到 writeback Stream，字段面=
 * {@code type} + 信封载荷扁平字段（sessionId/itineraryId/content），与改造前
 * WritebackEventPublisher 的 XADD 逐字段等价（消费端 WritebackEventConsumer 按字段名
 * 读取，零改动兼容）；stream key/group/gray 键不变。</p>
 *
 * <p>发布失败（Redis 异常/载荷解析）返回 false 并 warn，不抛出——调用方回退同步执行。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@Component
public class RedisStreamEventBus implements EventBusPort {

    /** writeback Stream key（与 WritebackEventPublisher.STREAM_KEY 同源，Y-3a 逐字包裹） */
    public static final String DEFAULT_STREAM_KEY = "travel:chat:writeback";

    private static final ObjectMapper MAPPER = JsonUtils.getMapper();
    private static final TypeReference<Map<String, String>> PAYLOAD_TYPE = new TypeReference<>() {
    };

    private final StringRedisTemplate redisTemplate;
    private final String streamKey;

    public RedisStreamEventBus(StringRedisTemplate redisTemplate,
            @Value("${travel.eventbus.redis.stream-key:" + DEFAULT_STREAM_KEY + "}") String streamKey) {
        this.redisTemplate = redisTemplate;
        this.streamKey = streamKey;
    }

    @Override
    public boolean publish(EventEnvelope envelope) {
        try {
            Map<String, String> payload = MAPPER.readValue(envelope.payloadJson(), PAYLOAD_TYPE);
            Map<String, String> fields = new HashMap<>(payload.size() + 2);
            fields.put("type", envelope.type());
            // CA-4c④：eventId 随流下发（消费端 SETNX 幂等去重的键源；历史消息缺该字段天然兼容）
            if (envelope.eventId() != null) {
                fields.put("eventId", envelope.eventId());
            }
            fields.putAll(payload);
            // CA-4c/R4-1：XADD 增 MAXLEN~10000 近似上限（防灰度关闭期无界积压；行为披露：超限裁最旧）
            redisTemplate.opsForStream().add(
                    org.springframework.data.redis.connection.stream.StreamRecords.newRecord()
                            .in(streamKey).ofMap(fields),
                    org.springframework.data.redis.connection.RedisStreamCommands.XAddOptions
                            .maxlen(10_000L).approximateTrimming(true));
            return true;
        } catch (Exception e) {
            log.warn("[RedisStreamEventBus] XADD 失败: type={}, key={}, error={}",
                    envelope.type(), envelope.key(), e.getMessage());
            return false;
        }
    }
}
