package com.travel.domain.pipeline.route;

import com.travel.domain.pipeline.ChatRoutingStep;
import com.travel.common.config.ChatIntent;
/**
 * BJ-12：意图路由第 8 SPI（R7 三组实锚：recall/direct/supervisor，非 per-intent）。
 * 契约=supports 三组谓词+同步/流式双 answer；ctx 携带 sinks/cancellation（R7）。
 * 注册=ChatRoutingStep Map 分派（E-72 两步：beanName→name() 业务键）。
 */
public interface IntentRouteHandler {

    /** SPI 业务键（E-72 name() 语义族；routerOf 改读本值）："recall"/"direct"/"supervisor"。 */
    String name();

    boolean supports(ChatIntent intent);

    /** 同步态（composed/sessionHits 等）。 */
    ChatRoutingStep.RouteResult answer(RouteContext ctx) throws Exception;

    /** 流式态（ctx 内含 tokenSink/thinkingSink/cancellation）。 */
    ChatRoutingStep.StreamRouteResult answerStream(RouteContext ctx);
}
