package com.agentic.framework.etl.event;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.HashMap;
import java.util.Map;

/**
 * Y-3a：EventBusPort 的 Redis Stream 等价实现（writeback 试点）。
 *
 * <p>现有 writeback Stream 语义<b>逐字包裹</b>：XADD 到 writeback Stream，字段面=
 * {@code type} + 信封载荷扁平字段（sessionId/宿主业务键/content），与改造前
 * WritebackEventPublisher 的 XADD 逐字段等价（消费端 WritebackEventConsumer 按字段名
 * 读取，零改动兼容）；stream key/group/gray 键不变。</p>
 *
 * <p>发布失败（Redis 异常/载荷解析）返回 false 并 warn，不抛出——调用方回退同步执行。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
public class RedisStreamEventBus implements EventBusPort {

    /** CG-D2/E-96 + CJ-C1：键域经 AgenticNamespace 派生，默认流键中立化
     *  {@code ns+":eventbus:writeback"}（原 {ns}:chat:writeback=框架默认携带业务字面量——
     *  中立残留 3 严格面之一；:dlq/:consumed 派生键自动跟随）；显式键
     *  {@code agentic.eventbus.redis.stream-key} 优先（回滚=显式配旧值，双侧同配）。
     *  运维：旧流数据迁移=XTRIM SOP，审计段执行（C1 旧流 XTRIM=待审计清单#10）。 */
    public static String streamKeyOf(org.springframework.core.env.Environment env) {
        // CV-H1⑦：缺省流键 :eventbus:writeback 退役（业务字面出框架）——流键必填 fail-fast；
        // 回退=业务 yml 显式配旧值（占位符 ${agentic.namespace:app} 前缀面）双侧同配
        String key = env.getProperty("agentic.eventbus.redis.stream-key");
        if (key == null || key.isBlank()) {
            throw new IllegalStateException(
                    "agentic.eventbus.redis.stream-key 未配置（CV-H1⑦ 缺省流键退役——业务 yml 须显式流键）");
        }
        return key;
    }

    // CI-D3：裸 mapper 收敛 JsonOps 单源（加配置=JavaTimeModule/WRITE_DATES 禁用/FAIL_ON 关，
    // 序列化字节语义保持变化：读写同走新单源 round-trip 不变，R3 判例禁字节断言）
    private static final ObjectMapper MAPPER = com.agentic.framework.core.util.JsonOps.getMapper();
    private static final TypeReference<Map<String, String>> PAYLOAD_TYPE = new TypeReference<>() {
    };

    private final StringRedisTemplate redisTemplate;
    private final String streamKey;

    /** Spring 装配面：E-96 派生键（ns 拼接，显式 agentic 键优先） */
    @org.springframework.beans.factory.annotation.Autowired
    public RedisStreamEventBus(StringRedisTemplate redisTemplate,
            org.springframework.core.env.Environment env) {
        this(redisTemplate, streamKeyOf(env));
    }

    /** 测试/手工面：显式 stream key 直入 */
    public RedisStreamEventBus(StringRedisTemplate redisTemplate, String streamKey) {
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
