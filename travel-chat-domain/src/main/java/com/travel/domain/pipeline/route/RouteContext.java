package com.travel.domain.pipeline.route;

import com.travel.common.config.ChatIntent;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import com.agentic.framework.stream.service.cancellation.TurnCancellation;

/**
 * BJ-12：意图路由上下文（R7：ctx 含 sinks/cancellation；resumeSeed=T-5c 同键重试）。
 * BW-4b：clientMessageId（降级重跑护栏的台账键取值口；阻塞 route() 路径恒 null）。
 */
public record RouteContext(
        ChatIntent intent,
        String composed,
        Long userId,
        String sessionId,
        List<Map<String, Object>> sessionHits,
        TurnCancellation cancellation,
        Consumer<String> tokenSink,
        BiConsumer<String, String> thinkingSink,
        Map<String, String> resumeSeed,
        String clientMessageId) {
}
