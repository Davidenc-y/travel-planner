package com.travel.domain.pipeline.route;

import com.travel.domain.pipeline.ChatRoutingStep;
import com.travel.common.config.ChatIntent;
import org.springframework.stereotype.Component;

import com.travel.domain.agent.TravelSupervisorAgent;

import lombok.RequiredArgsConstructor;

/**
 * BJ-12：RECALL 组路由（F85 轻量回顾管线，方法体自 ChatRoutingStep case 逐字迁移）。
 */
@Component
@org.springframework.core.annotation.Order(1)
@RequiredArgsConstructor
public class RecallRouteHandler implements IntentRouteHandler {

    private final TravelSupervisorAgent supervisorAgent;

    @Override
    public String name() {
        return "recall";
    }

    @Override
    public boolean supports(ChatIntent intent) {
        return intent == ChatIntent.RECALL;
    }

    @Override
    public ChatRoutingStep.RouteResult answer(RouteContext ctx) throws Exception {
        // F85：轻量回顾管线（itinerary_day 骨架 + LLM 润色，零编造）
        TravelSupervisorAgent.PlanningResult result =
                supervisorAgent.answerRecall(ctx.composed(), ctx.sessionHits());
        return new ChatRoutingStep.RouteResult(result.answer(), result.totalTokens(), false);
    }

    @Override
    public ChatRoutingStep.StreamRouteResult answerStream(RouteContext ctx) {
        var sink = ctx.tokenSink() == null ? (java.util.function.Consumer<String>) t -> {
        } : ctx.tokenSink();
        TravelSupervisorAgent.PlanningResult result =
                supervisorAgent.answerRecallStream(ctx.composed(), ctx.sessionHits(), sink, ctx.cancellation());
        return new ChatRoutingStep.StreamRouteResult(result.answer(), result.totalTokens(), false, true);
    }
}
