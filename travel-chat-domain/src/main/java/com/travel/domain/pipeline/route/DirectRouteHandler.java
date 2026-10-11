package com.travel.domain.pipeline.route;

import com.travel.domain.pipeline.ChatRoutingStep;
import com.travel.common.config.ChatIntent;
import org.springframework.stereotype.Component;

import com.travel.domain.agent.TravelSupervisorAgent;

import lombok.RequiredArgsConstructor;

/**
 * BJ-12：direct 组路由（F85 入口直答：PROFILE/CHAT/FUNCTIONAL，不触发 supervisor 主图）。
 */
@Component
@org.springframework.core.annotation.Order(2)
@RequiredArgsConstructor
public class DirectRouteHandler implements IntentRouteHandler {

    private final TravelSupervisorAgent supervisorAgent;

    @Override
    public String name() {
        return "direct";
    }

    @Override
    public boolean supports(ChatIntent intent) {
        return intent == ChatIntent.PROFILE || intent == ChatIntent.CHAT || intent == ChatIntent.FUNCTIONAL;
    }

    @Override
    public ChatRoutingStep.RouteResult answer(RouteContext ctx) throws Exception {
        // F85：入口直答（不触发 supervisor，覆盖优先级 system 指令）
        TravelSupervisorAgent.PlanningResult result =
                supervisorAgent.answerDirect(ctx.composed(), ctx.userId());
        return new ChatRoutingStep.RouteResult(result.answer(), result.totalTokens(), false);
    }

    @Override
    public ChatRoutingStep.StreamRouteResult answerStream(RouteContext ctx) {
        var sink = ctx.tokenSink() == null ? (java.util.function.Consumer<String>) t -> {
        } : ctx.tokenSink();
        TravelSupervisorAgent.PlanningResult result =
                supervisorAgent.answerDirectStream(ctx.composed(), ctx.userId(), sink, ctx.cancellation());
        return new ChatRoutingStep.StreamRouteResult(result.answer(), result.totalTokens(), false, true);
    }
}
