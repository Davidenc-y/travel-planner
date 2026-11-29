package com.travel.memory.pipeline;

import com.agentic.framework.core.namespace.AgenticNamespaceKeys;
import com.fasterxml.jackson.core.type.TypeReference;
import com.agentic.framework.core.AgenticNamespace;
import com.travel.common.util.JsonUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Value;

import java.time.Duration;
import java.util.Collections;
import java.util.Map;
import java.util.Set;

/**
 * M6-36：聊天轮次中断标记与断点快照（Redis 临时态，不落库）。
 *
 * <ul>
 *   <li>中断标记 {@code {ns}:chat:interrupt:{clientMessageId}}（TTL 5min）：路由前/落库前
 *       检查，命中则终止并保持幂等 FAILED；</li>
 *   <li>断点快照 {@code {ns}:chat:breakpoint:{sessionId}:{clientMessageId}}（TTL 30min，
 *       JSON）：步骤 3~7 产物，重试时跳过上下文组装直达路由。</li>
 * </ul>
 *
 * <p>与 SessionMemoryServiceImpl 的 Redis 用法一致（StringRedisTemplate + JsonUtils）。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChatBreakpointStore {

    @Value("${agentic.namespace}")
    private String namespace = "travel";
    private static final Duration INTERRUPT_TTL = Duration.ofMinutes(5);
    private static final Duration BREAKPOINT_TTL = Duration.ofMinutes(30);

    private final StringRedisTemplate redisTemplate;

    public void markInterrupted(String clientMessageId) {
        if (clientMessageId == null || clientMessageId.isBlank()) {
            return;
        }
        redisTemplate.opsForValue().set(interruptPrefix() + clientMessageId, "1", INTERRUPT_TTL);
    }

    /**
     * CV-A2（E-188）：中断标志携带尝试身份——键不变，值由 "1" 改为 epoch 十进制串；
     * {@code attemptEpoch<=0} 写旧值 {@code "1"}=兼容旧读者。无 epoch 重载由 A4 迁移
     * 调用点后删除。
     */
    public void markInterrupted(String clientMessageId, long attemptEpoch) {
        if (clientMessageId == null || clientMessageId.isBlank()) {
            return;
        }
        String value = attemptEpoch <= 0 ? "1" : String.valueOf(attemptEpoch);
        redisTemplate.opsForValue().set(interruptPrefix() + clientMessageId, value, INTERRUPT_TTL);
    }

    public boolean isInterrupted(String clientMessageId) {
        if (clientMessageId == null || clientMessageId.isBlank()) {
            return false;
        }
        return Boolean.TRUE.equals(redisTemplate.hasKey(interruptPrefix() + clientMessageId));
    }

    /**
     * CV-A2（E-188）：带尝试身份的中断判定——{@code attemptEpoch<=0} 沿旧语义
     * （键存在即真）；{@code attemptEpoch>0} 仅当值等于该尝试身份才真。旧读者写下的
     * {@code "1"} 只会对 {@code attemptEpoch==1} 的尝试判真（会话首个尝试；兼容窗口，
     * 可接受）。
     */
    public boolean isInterrupted(String clientMessageId, long attemptEpoch) {
        if (clientMessageId == null || clientMessageId.isBlank()) {
            return false;
        }
        if (attemptEpoch <= 0) {
            return Boolean.TRUE.equals(redisTemplate.hasKey(interruptPrefix() + clientMessageId));
        }
        String value = redisTemplate.opsForValue().get(interruptPrefix() + clientMessageId);
        return value != null && value.equals(String.valueOf(attemptEpoch));
    }

    public void clearInterrupt(String clientMessageId) {
        if (clientMessageId == null || clientMessageId.isBlank()) {
            return;
        }
        redisTemplate.delete(interruptPrefix() + clientMessageId);
    }

    public void saveBreakpoint(String sessionId, String clientMessageId, Map<String, Object> snapshot) {
        if (sessionId == null || clientMessageId == null || snapshot == null) {
            return;
        }
        redisTemplate.opsForValue().set(
                breakpointKey(sessionId, clientMessageId),
                JsonUtils.toJson(snapshot),
                BREAKPOINT_TTL);
    }

    public Map<String, Object> loadBreakpoint(String sessionId, String clientMessageId) {
        if (sessionId == null || clientMessageId == null) {
            return Collections.emptyMap();
        }
        String json = redisTemplate.opsForValue().get(breakpointKey(sessionId, clientMessageId));
        if (json == null || json.isEmpty()) {
            return Collections.emptyMap();
        }
        try {
            Map<String, Object> map = JsonUtils.fromJson(
                    json, new TypeReference<Map<String, Object>>() {
                    });
            return map == null ? Collections.emptyMap() : map;
        } catch (Exception e) {
            log.warn("[ChatBreakpoint] 断点反序列化失败，按无断点处理: key={}", clientMessageId, e);
            return Collections.emptyMap();
        }
    }

    public void clearBreakpoint(String sessionId, String clientMessageId) {
        if (sessionId == null || clientMessageId == null) {
            return;
        }
        redisTemplate.delete(breakpointKey(sessionId, clientMessageId));
        clearInterrupt(clientMessageId);
    }

    /** 新轮次（同会话新消息）清理全部旧断点——旧任务重试按钮随之失效 */
    public void clearSessionBreakpoints(String sessionId) {
        if (sessionId == null) {
            return;
        }
        // CM-C9：KEYS→SCAN（对齐 EtlController/AdminCacheController 仓内先例：count(100)
        // 防 KEYS 阻塞 Redis 主线程；收集后逻辑不变）。keys 语义等价=单测 mock Cursor 面。
        Set<String> keys = new java.util.HashSet<>();
        try (org.springframework.data.redis.core.Cursor<String> cursor = redisTemplate.scan(
                org.springframework.data.redis.core.ScanOptions.scanOptions()
                        .match(breakpointPrefix() + sessionId + ":*").count(100).build())) {
            while (cursor.hasNext()) {
                keys.add(cursor.next());
            }
        }
        if (!keys.isEmpty()) {
            redisTemplate.delete(keys);
        }
    }

    private String breakpointKey(String sessionId, String clientMessageId) {
        return breakpointPrefix() + sessionId + ":" + clientMessageId;
    }

    private String interruptPrefix() {
        return AgenticNamespace.of(namespace).prefix() + "chat:interrupt:";
    }

    private String breakpointPrefix() {
        return AgenticNamespace.of(namespace).prefix() + "chat:breakpoint:";
    }
}
