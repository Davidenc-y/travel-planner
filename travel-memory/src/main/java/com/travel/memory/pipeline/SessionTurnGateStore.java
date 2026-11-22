package com.travel.memory.pipeline;

import com.agentic.framework.core.AgenticNamespace;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * CS-A1a：会话轮次门（epoch 位移判定，遗留#1 X1 跨实例原子性修复）。
 *
 * <p>键：{@code {ns}:chat:turn:epoch:{sessionId}}（INCR 领号，值=会话内单调递增轮次序）。
 * 语义：新轮 claim 覆盖式递增；在途轮在既有取消检查点读门，发现 myEpoch 小于当前值
 * =已被更新轮次取代 → 自弃（40906 语义不变）。E-189：轮次尝试身份化。</p>
 *
 * <p>Redis 故障 fail-open：claim 异常返回 -1（挂载方跳过位移检查）——沿
 * TurnCancellation.isCancelled 外部检查"抖动保守放行"先例（误停正常轮次比单节点跑完更糟）。</p>
 *
 * <p>ns 注入=构造参数位（B4 判例：@Value 反射禁→构造参数位合规；同族 ChatBreakpointStore
 * 为 @Value 字段形态，但其测试反射注入被 03 §5 反模式禁令排除，故本类按 P0⑩ 实测适配）。</p>
 */
@Slf4j
@Component
public class SessionTurnGateStore {

    private static final Duration TTL = Duration.ofDays(7);
    private final StringRedisTemplate redis;
    private final String keyPrefix; // AgenticNamespace.of(namespace).prefix() + "chat:turn:epoch:"（ChatBreakpointStore:125 同款）

    public SessionTurnGateStore(StringRedisTemplate redis,
                                @Value("${agentic.namespace}") String namespace) {
        this.redis = redis;
        this.keyPrefix = AgenticNamespace.of(namespace).prefix() + "chat:turn:epoch:";
    }

    /** 新轮领号；Redis 异常=-1（fail-open 信号）。 */
    public long claimEpoch(String sessionId) {
        try {
            String key = keyPrefix + sessionId;
            Long v = redis.opsForValue().increment(key);
            if (v != null && v.longValue() == 1L) {
                redis.expire(key, TTL);
            }
            return v == null ? -1L : v.longValue();
        } catch (Exception e) {
            log.warn("[TurnGate] claimEpoch fail-open: sessionId={}", sessionId, e);
            return -1L;
        }
    }

    /** myEpoch 是否已被更新轮次取代；键缺失/解析失败/Redis 异常一律 false（fail-open）。 */
    public boolean isDisplaced(String sessionId, long myEpoch) {
        if (myEpoch <= 0) {
            return false;
        }
        try {
            String v = redis.opsForValue().get(keyPrefix + sessionId);
            if (v == null) {
                return false;
            }
            return Long.parseLong(v) > myEpoch;
        } catch (Exception e) {
            return false;
        }
    }
}
