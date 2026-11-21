package com.travel.domain.pipeline.route;

import com.travel.domain.pipeline.ChatRoutingStep;
import com.travel.common.config.ChatIntent;
import org.springframework.stereotype.Component;

import com.travel.domain.agent.TravelSupervisorAgent;

/**
 * BJ-12：direct 组路由（F85 入口直答：PROFILE/CHAT/FUNCTIONAL，不触发 supervisor 主图）。
 */
@Component
@org.springframework.core.annotation.Order(2)
public class DirectRouteHandler implements IntentRouteHandler {

    private final TravelSupervisorAgent supervisorAgent;
    /** CR-A4：景点名超链接标注器（disabled=直通原文字节等价） */
    private final com.travel.domain.render.AttractionLinkAnnotator attractionLinkAnnotator;

    /** 旧 1 参便捷构造保留（测试直构调用点零改动）——disabled 标注器=标注面字节等价。 */
    public DirectRouteHandler(TravelSupervisorAgent supervisorAgent) {
        this(supervisorAgent, new com.travel.domain.render.AttractionLinkAnnotator(false, 12));
    }

    /** CR-A4：主构造（Spring 面直构；多构造器显式 @Autowired 主构造器=P0 反模式合规）。 */
    @org.springframework.beans.factory.annotation.Autowired
    public DirectRouteHandler(TravelSupervisorAgent supervisorAgent,
                              com.travel.domain.render.AttractionLinkAnnotator attractionLinkAnnotator) {
        this.supervisorAgent = supervisorAgent;
        this.attractionLinkAnnotator = attractionLinkAnnotator;
    }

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
        // CR-A4：景点名超链接标注（三面强制③——直答含景点内容同属标注面；修订⑤直答分支实证）
        String annotated = attractionLinkAnnotator.annotate(result.answer(),
                com.travel.domain.render.AttractionLinkAnnotator.candidateNamesOf(ctx.composed()));
        return new ChatRoutingStep.RouteResult(annotated, result.totalTokens(), false);
    }

    @Override
    public ChatRoutingStep.StreamRouteResult answerStream(RouteContext ctx) {
        var sink = ctx.tokenSink() == null ? (java.util.function.Consumer<String>) t -> {
        } : ctx.tokenSink();
        TravelSupervisorAgent.PlanningResult result =
                supervisorAgent.answerDirectStream(ctx.composed(), ctx.userId(), sink, ctx.cancellation());
        // CR-A4：景点名超链接标注（三面强制③——直答流式分支同律）
        String annotated = attractionLinkAnnotator.annotate(result.answer(),
                com.travel.domain.render.AttractionLinkAnnotator.candidateNamesOf(ctx.composed()));
        return new ChatRoutingStep.StreamRouteResult(annotated, result.totalTokens(), false, true);
    }
}
