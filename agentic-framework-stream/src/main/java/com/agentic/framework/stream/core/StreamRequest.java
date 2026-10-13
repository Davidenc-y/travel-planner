package com.agentic.framework.stream.core;

import java.util.Map;

/**
 * M6：领域流式请求（传输层无关）。
 *
 * <p>E-104④ 属性袋键契约（BP-3 冻结全列；新增键须先在此登记）：</p>
 * <ul>
 *   <li>{@code model}——请求级模型覆写（String，可空）；chat 域消费（ChatStreamServiceImpl.modelOf）</li>
 *   <li>{@code anchorIds}——消息内锚定快照 per-turn truth（List&lt;Number&gt;，消费侧归一 List&lt;Long&gt;）；chat 域消费（anchorIdsOf）</li>
 *   <li>{@code preferences}——偏好标签（Map 或可 Jackson 归一形态，可空）；chat 域消费（preferencesOf）</li>
 *   <li>{@code req}——行程生成请求体 DTO（planning 域业务类型）；planning 域消费（ItineraryStreamingPipeline.preflight）</li>
 *   <li>{@code ragType}——检索类型（String 形态，缺省 hybrid）；knowledge 域消费（RagStreamingPipeline）</li>
 *   <li>{@code topK}——检索条数（Number 形态字符串，缺省 10）；knowledge 域消费（RagStreamingPipeline）</li>
 * </ul>
 */
public record StreamRequest(
        String domain,
        Long userId,
        String sessionId,
        String input,
        String clientMessageId,
        Map<String, Object> attributes,
        /** A-P2：客户端断线重连携带的 Last-Event-ID（1-based 事件序号） */
        String lastEventId) {

    public StreamRequest {
        attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
    }
}
