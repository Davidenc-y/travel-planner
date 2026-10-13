package com.agentic.framework.stream.transport;

import java.util.Map;

import reactor.core.publisher.Flux;

import com.agentic.framework.stream.core.StreamEvent;

/**
 * BJ-5：流式响应渲染内部策略（E-90——framework 内部策略面，不入 SPI 扩展契约；
 * 消费点=BJ-6 双控制器经 AcceptNegotiator 分派）。
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public interface StreamResponseRenderer {

    /** 渲染选项（SSE 面消费 timeout/keepalive；JSON 面忽略）。 */
    record RenderOptions(long timeoutMs, long keepaliveMs) {

        public static RenderOptions of(long timeoutMs, long keepaliveMs) {
            return new RenderOptions(timeoutMs, keepaliveMs);
        }
    }

    /** 渲染：返回聚合 Map（R16 体由 BJ-6 控制器映射；BP-5 自 Object 收窄——
     * BN-4 终删后本策略面仅 JSON 形态，唯一实现者实返 LinkedHashMap）。 */
    Map<String, Object> render(Flux<StreamEvent> events, RenderOptions options);
}
