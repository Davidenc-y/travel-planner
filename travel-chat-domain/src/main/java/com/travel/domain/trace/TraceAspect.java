package com.travel.domain.trace;

import com.agentic.framework.stream.cancellation.TurnInterruptedException;

import com.agentic.framework.trace.core.TraceContext;
import com.agentic.framework.trace.core.TraceGateway;
import com.agentic.framework.trace.config.AgenticTraceProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.stereotype.Component;
import com.travel.memory.facade.MemoryFacade;

import java.util.UUID;

/**
 * Agent 追溯入口切面（F89）：AOP 覆盖 ChatService/ItineraryService 用户面入口。
 *
 * <p>只负责 begin/end 生命周期与基础字段（type/status/duration/endpoint）；
 * user/session/path/tokens 由服务层与 Agent 层填充（TraceContext）。</p>
 */
@Slf4j
@Aspect
@Component
@RequiredArgsConstructor
public class TraceAspect {

    private final TraceGateway traceGateway;
    /** BO-2a：注入迁移 AgenticTraceProperties（E-103①；镜像五字段全等，键值经桥接等价）。 */
    private final AgenticTraceProperties properties;
    /** M3-9：请求内消息快照生命周期（与 TraceContext 同生命周期，finally 必清理） */
    private final MemoryFacade memoryFacade;

    /** CX-F5 op2：模型名改读注册表主角色默认键（原 @Value travel.ai.models.main 无默认
     *  强制键=陈旧键残留；注册表缺席/缺 main 默认落 "unknown"）。Y-chat 旧键保留一版
     *  （其它读者预检 grep：仅本类与本 yml 注释面）。 */
    private final org.springframework.beans.factory.ObjectProvider<com.agentic.framework.gateway.core.ModelRegistry> modelRegistryProvider;

    private static final String UNKNOWN_MODEL = "unknown";

    /** CX-F5 op2：包可见=单测直驱（StreamingRedactingSink 同判例）。 */
    String modelName() {
        var registry = modelRegistryProvider.getIfAvailable();
        if (registry == null) {
            return UNKNOWN_MODEL;
        }
        try {
            var d = registry.defaultOf("main");
            return d == null ? UNKNOWN_MODEL : d.key();
        } catch (Exception e) {
            return UNKNOWN_MODEL; // 注册表缺 main 默认=unknown（不阻断追溯面）
        }
    }

    /**
     * 追溯切点：聊天三入口（消息 / 流式）+ 行程表单入口（生成 / 续跑；流式生成内部同样调 generate）。
     *
     * <p>CY 事故修复（2026-12-15）：行程入口此前写作 {@code com.travel.domain.service..*Service+.generate(..)}，
     * 而行程服务早已迁到 {@code com.travel.planning.service.itinerary}——切点静默失配，表单路径自迁移起
     * 没有追溯、没有单次请求门、不进每用户账。本模块不依赖 travel-planning，切点只能写字符串
     * （IDEA 静态分析会报 Cannot resolve symbol；Maven 不校验字符串），所以用常量承载，
     * 由 {@code TraceAspectPointcutTest} 对真实类逐一断言匹配——类再搬家时测试先红，而不是线上静默失效。</p>
     *
     * <p>AD-2a：ChatService 接口化后 runStream 经 ChatStreamExecutor 继承链声明，
     * 类型限定须用 + 子类型通配否则 execution 切点静默失配（trace 丢失）。</p>
     */
    public static final String POINTCUT =
            "execution(* com.travel.domain.service.chat.ChatService+.sendMessage(..))"
            + " || execution(* com.travel.domain.service.chat.ChatService+.runStream(..))"
            + " || execution(* com.travel.planning.service.itinerary.ItineraryService+.generate(..))"
            + " || execution(* com.travel.planning.service.itinerary.ItineraryService+.resume(..))";

    @Around(POINTCUT)
    public Object around(ProceedingJoinPoint pjp) throws Throwable {
        // CV-I1③：beginRequest 空链退役（快照面已随 E-132/CA-audit7 退役,全链 no-op）
        TraceContext.Holder holder = null;
        try {
            if (!properties.isEnabled()) {
                return pjp.proceed();
            }
            String method = pjp.getSignature().getName();
            boolean isResume = "resume".equals(method);
            boolean isGenerate = "generate".equals(method) || isResume;
            String type = isGenerate ? "itinerary" : "chat";
            // M7-8：SSE/WebFlux 路径（runStream）单独标记流式端点；JSON 路径保持原样
            String endpoint = isResume
                    ? "POST /api/v1/itineraries/{id}/resume"
                    : isGenerate
                    ? "POST /api/v1/itineraries/generate"
                    : "runStream".equals(method)
                            ? "POST /api/v1/chat/sessions/{id}/messages/stream"
                            : "POST /api/v1/chat/sessions/{id}/messages";
            String requestId = UUID.randomUUID().toString();
            holder = TraceContext.begin(requestId);
            holder.trace.setTraceType(type);
            holder.trace.setEndpoint(endpoint);
            holder.trace.setModelName(modelName()); // CX-F5 op2：注册表主角色键惰性解析
            holder.path.add(type);
            // 行程入口的归属是显式入参（generate(req, userId) / resume(id, userId)）——续跑路径不经编排器的填充分支，这里统一回填
            if (isGenerate && holder.trace.getUserId() == null && pjp.getArgs().length >= 2
                    && pjp.getArgs()[1] instanceof Long itineraryUserId) {
                holder.trace.setUserId(itineraryUserId);
            }
            // CW-F3（#137）：兜底从入参回填 userId/sessionId（防重试/早退路径跳过 ChatIntentStep 时 trace 身份为空）
            backfillOwnerFromArgs(holder, pjp.getArgs());
            Object result = pjp.proceed();
            // CX 实弹修正（2026-12-07）：JSON 路径 COMPLETED 重放轮（零模型调用）不落 trace——与流式路径
            // 对齐（流式重放在进入 runStream 前已短路，切点不触发=零 trace）；此前落一条 0 token/SUCCESS
            // 空行污染看板轮次统计。标记由 ChatServiceImpl 重放分支写入路径
            if (holder.path.size() == 2 && com.travel.domain.service.chat.ChatServiceImpl.REPLAY_PATH_MARK.equals(
                    holder.path.get(1))) {
                return result;
            }
            // 行程入口的幂等命中（已有行程直接返回，零模型调用）同理不落 trace——否则每次重试刷一行 0 token/SUCCESS
            if ("itinerary".equals(holder.trace.getTraceType()) && holder.totalTokens == 0) {
                return result;
            }
            holder.trace.setOutputLength(outputLengthOf(result));
            // M8-2：检索链路降级（如预检索失败返回 "[]"）时，成功响应标注 DEGRADED，
            // 让“知识库不可用但回答正常”的事件可观测（FAILED 会误伤用户面成功率）
            if (holder.degradedReason != null) {
                traceGateway.end(holder, "DEGRADED", "DEGRADED:" + holder.degradedReason);
            } else {
                traceGateway.end(holder, "SUCCESS", null);
            }
            return result;
        } catch (Throwable e) {
            // M7-8：轮次中断（TurnInterruptedException）——CV-A6（#53）：不再静默跳过，
            // 记 INTERRUPTED trace（status 列 VARCHAR(16) 容 11 字符；错误面=TURN_INTERRUPTED），
            // 中断可观测进 trace 看板；成功/其他异常照常记录
            if (e instanceof com.agentic.framework.stream.cancellation.TurnInterruptedException) {
                traceGateway.end(holder, "INTERRUPTED", "TURN_INTERRUPTED");
            } else {
                traceGateway.end(holder, statusOf(e), e.getMessage() == null
                        ? e.getClass().getSimpleName() : e.getMessage().substring(0,
                        Math.min(500, e.getMessage().length())));
            }
            throw e;
        } finally {
            // CV-I1③：endRequest 空链退役（同上）
            TraceContext.clear();
        }
    }

    /**
     * M4-7（前置修复 5）：异常链含 TimeoutException 时记 TIMEOUT（该状态枚举
     * 自 F89 定义以来无写入点，失败统计看板分母不准）。
     */
    public static String statusOf(Throwable e) {
        Throwable cur = e;
        int depth = 0;
        while (cur != null && depth < 16) {
            if (cur instanceof java.util.concurrent.TimeoutException) {
                return "TIMEOUT";
            }
            cur = cur.getCause();
            depth++;
        }
        return "FAILED";
    }

    private static int outputLengthOf(Object result) {
        if (result == null) {
            return 0;
        }
        String s = result.toString();
        return Math.min(s.length(), 100000);
    }

    /** CW-F3（#137）：从切点入参中兜底回填 trace 的 userId/sessionId（仅当当前 sessionId 为空时）。 */
    static void backfillOwnerFromArgs(TraceContext.Holder holder, Object[] args) {
        if (holder == null || holder.trace == null || args == null || args.length == 0) {
            return;
        }
        if (holder.trace.getSessionId() != null && !holder.trace.getSessionId().isBlank()) {
            return;
        }
        for (Object arg : args) {
            if (arg instanceof com.travel.domain.service.chat.ChatTurnRequest req) {
                if (req.userId() != null && holder.trace.getUserId() == null) {
                    holder.trace.setUserId(req.userId());
                }
                if (req.sessionId() != null && !req.sessionId().isBlank()) {
                    holder.trace.setSessionId(req.sessionId());
                }
                return;
            }
        }
    }
}
