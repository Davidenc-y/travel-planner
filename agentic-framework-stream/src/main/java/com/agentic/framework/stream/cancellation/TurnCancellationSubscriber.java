package com.agentic.framework.stream.cancellation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.agentic.framework.stream.cancellation.registry.TurnCancellationRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;

import java.util.Map;

/**
 * M6-44：轮次取消广播订阅者。
 *
 * <p>收到 {@code {"sessionId": ..., "clientMessageId": ...}} 后取消本地登记表
 * （幂等：重复/多实例广播无害）；非法 payload 仅 WARN 不抛。</p>
 *
 * <p>AR-5（2026-09-30 审计）：onMessage 挂接 AK-3d 通道计数打点
 * （成功取消=recordConsumed，非法 payload=recordRejected；ObjectProvider 软化，
 * 窄测试上下文缺 registry bean=跳过打点，取消语义零变化）。</p>
 */
@Slf4j
@RequiredArgsConstructor
public class TurnCancellationSubscriber implements MessageListener {

    /** AR-5：注册中心 consumerKey（与 ChatCancellationPubSubConfig 注册行同源）。 */
    static final String CONSUMER_KEY = "chat-cancellation";

    private final TurnCancellationRegistry cancellationRegistry;
    private final ChatCancellationPubSubProperties props;
    private final ObjectMapper objectMapper;
    /** AR-5：观测面打点（getIfAvailable()=null 时零行为）。 */
    private final ObjectProvider<CancellationObservabilityPort> cancellationObserverProvider;

    @Override
    @SuppressWarnings("unchecked")
    public void onMessage(Message message, byte[] pattern) {
        if (!props.isEnabled() || message == null || message.getBody() == null) {
            return;
        }
        try {
            Map<String, Object> payload = objectMapper.readValue(
                    message.getBody(), Map.class);
            Object key = payload.get("clientMessageId");
            if (key instanceof String s && !s.isBlank()) {
                Object epochObj = payload.get("attemptEpoch");
                if (epochObj instanceof Number epochNum) {
                    // CV-A1（E-188）：读到尝试身份才取消；身份未知（<=0）=通配为当前轮
                    cancellationRegistry.cancel(s, epochNum.longValue());
                    recordConsumed();
                } else {
                    // CV-A1（E-188）：缺尝试身份的广播不取消（防陈旧/异构源误停当前轮）
                    log.warn("[CancellationSub] 广播缺 attemptEpoch，不取消");
                    recordRejected();
                }
            }
        } catch (Exception e) {
            log.warn("[CancellationSub] 忽略非法广播消息: {}", e.getMessage());
            recordRejected();
        }
    }

    private void recordConsumed() {
        CancellationObservabilityPort observer = cancellationObserverProvider.getIfAvailable();
        if (observer != null) {
            observer.recordConsumed(CONSUMER_KEY);
        }
    }

    private void recordRejected() {
        CancellationObservabilityPort observer = cancellationObserverProvider.getIfAvailable();
        if (observer != null) {
            observer.recordRejected(CONSUMER_KEY);
        }
    }
}
