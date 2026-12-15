package com.travel.domain.pipeline.route;

import com.agentic.framework.stream.cancellation.TurnCancellation;
import com.agentic.framework.workflow.support.GroundingChecker;
import com.travel.domain.agent.executors.StreamRouteSupport;
import com.travel.domain.agent.render.SupervisorResponseSupport;
import com.travel.domain.config.QualityGateProperties;
import com.travel.domain.render.AttractionLinkAnnotator;
import com.travel.domain.workflow.ArtifactConflictPort;
import com.travel.memory.knowledge.RagQualityCounters;
import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * CW-K1：合并 {@link SupervisorRouteHandler} 中 answer() 与 answerStream() 逐行同构的后处理链：
 * 引用校验与标注 → REFINE/PLANNING 保留性观测 → 冲突软提示 → 质量门/冲突硬阻断 →
 * 写回前取消终检与切片/行程写回 → 写回思考事件 → 景点超链接标注。
 */
@Slf4j
final class SupervisorPostProcessor {

    /** CX 实弹修正（2026-12-07）：失败特征码 → 业务异常（null=原因未知，走通用兜底）。
     *  预算窗用尽的消息与 ModelQuotaExceptionSupport.rethrowIfBudgetExceeded 同文案。 */
    static com.travel.common.exception.BusinessException modelFailureException(String failureCode) {
        if (com.travel.domain.agent.support.DegradeMarkers.MODEL_FAILURE_ARREARAGE.equals(failureCode)) {
            return new com.travel.common.exception.BusinessException(
                    com.travel.common.exception.ErrorCode.MODEL_QUOTA_EXCEEDED.code(),
                    com.travel.common.exception.ErrorCode.MODEL_QUOTA_EXCEEDED.message());
        }
        if (com.travel.domain.agent.support.DegradeMarkers.MODEL_FAILURE_BUDGET.equals(failureCode)) {
            return new com.travel.common.exception.BusinessException(
                    com.travel.common.exception.ErrorCode.USAGE_LIMIT_EXCEEDED.code(),
                    "模型用量已达本时段服务上限，请稍后再试");
        }
        if (com.travel.domain.agent.support.DegradeMarkers.MODEL_FAILURE_RATE_LIMITED.equals(failureCode)) {
            return new com.travel.common.exception.BusinessException(
                    com.travel.common.exception.ErrorCode.RATE_LIMITED.code(),
                    com.travel.common.exception.ErrorCode.RATE_LIMITED.message());
        }
        return null;
    }

    /** fallback=true：终答是兜底文案（幂等登记 FAILED=同键重试重新执行，不重放兜底）。 */
    record PostResult(String answer, Long writtenItineraryId, boolean fallback) {
        PostResult(String answer, Long writtenItineraryId) {
            this(answer, writtenItineraryId, false);
        }
    }

    private final GroundingChecker groundingChecker;
    private final RagQualityCounters ragQualityCounters;
    private final ArtifactConflictPort itineraryConflictPort;
    private final QualityGateProperties qualityGateProperties;
    private final AttractionLinkAnnotator attractionLinkAnnotator;
    private final @org.springframework.lang.Nullable com.travel.domain.agent.support.ToolDocIdLedger toolDocIdLedger;

    SupervisorPostProcessor(
            GroundingChecker groundingChecker,
            RagQualityCounters ragQualityCounters,
            ArtifactConflictPort itineraryConflictPort,
            QualityGateProperties qualityGateProperties,
            AttractionLinkAnnotator attractionLinkAnnotator,
            @org.springframework.lang.Nullable com.travel.domain.agent.support.ToolDocIdLedger toolDocIdLedger) {
        this.groundingChecker = groundingChecker;
        this.ragQualityCounters = ragQualityCounters;
        this.itineraryConflictPort = itineraryConflictPort;
        this.qualityGateProperties = qualityGateProperties;
        this.attractionLinkAnnotator = attractionLinkAnnotator;
        this.toolDocIdLedger = toolDocIdLedger;
    }

    PostResult process(
            String rawAnswer,
            String composed,
            String sessionId,
            List<Map<String, Object>> sessionHits,
            String routePlanJson,
            List<String> placeholderWords,
            boolean recordRetention,
            TurnCancellation cancellation,
            BiConsumer<String, String> think,
            UnaryOperator<String> conflictObserver,
            Runnable chunkWriter,
            Supplier<Long> writebackSupplier) {
        // 0. CX 实弹修正（2026-12-07）：全段降级=模型服务不可用（实弹：模型欠费时四路子代理调用
        //    全部失败，四段占位被当作成功回答，再被追加"有效景点不足，建议更换城市"的误导性提示）。
        //    处置：终答=规划兜底文案、不写回、幂等登记 FAILED、trace 标 DEGRADED——不走下方质量门软提示。
        if (StreamRouteSupport.isFullyDegraded(rawAnswer)) {
            com.travel.domain.agent.support.DegradeMarkers.markModelDegraded();
            // 失败原因可知时上抛对应业务码（用户得到可行动的指引，而不是"处理请求时出现错误"）：
            // 欠费（400+Arrearage）→40303；预算窗用尽→40309；供应商限流→40301。段过滤已识别并记录。
            String requestId = com.agentic.framework.trace.core.TraceContext.active()
                    ? com.agentic.framework.trace.core.TraceContext.current().requestId : null;
            com.travel.common.exception.BusinessException specific = modelFailureException(
                    com.travel.domain.agent.support.DegradeMarkers.consumeModelFailure(requestId));
            if (specific != null) {
                log.warn("[ChatRouting][model-outage] 全段降级且命中已知模型失败特征，上抛 code={}: sessionId={}",
                        specific.getCode(), sessionId);
                throw specific;
            }
            log.warn("[ChatRouting][model-outage] 全段降级：模型服务不可用，按规划兜底处理: sessionId={}", sessionId);
            think.accept("writeback", "行程未写回（模型服务不可用）");
            return new PostResult(
                    com.travel.domain.agent.support.DegradeMarkers.PLANNING_FALLBACK, null, true);
        }
        // 1. 引用校验 + 未命中标注 + 幻觉计数（CY-A4：extraNames=历史行程切片 ∪ 工具检索名字台账；
        //    台账在图执行之后、编排器 finally 清理之前读取=正是本轮子代理工具检索到的名字。
        //    CY-gate-A fix：extraNames=观测面——任何异常降级为空集不断主路）
        java.util.Set<String> extraNames = new java.util.LinkedHashSet<>();
        try {
            extraNames.addAll(SupervisorResponseSupport.extractPreviousAttractionNames(groundingChecker, sessionHits));
            if (toolDocIdLedger != null && com.agentic.framework.trace.core.TraceContext.active()) {
                extraNames.addAll(toolDocIdLedger.peekNames(com.agentic.framework.trace.core.TraceContext.current().requestId));
            }
        } catch (Exception extraNamesFailure) {
            log.debug("[ChatRouting] extraNames 观测面失败（降级空集，不断主路）: {}",
                    extraNamesFailure.getMessage());
        }
        String answer = StreamRouteSupport.annotateGroundingWithCount(
                groundingChecker, composed, rawAnswer, ragQualityCounters, extraNames);
        // 2. 保留性观测
        if (recordRetention) {
            SupervisorResponseSupport.recordRetention(groundingChecker, sessionHits, answer);
        }
        // 3. 冲突观测软提示
        answer = conflictObserver.apply(answer);
        // 4. 质量门 + ERROR 冲突阻断
        String qualityNotice = StreamRouteSupport.writebackQualityGateNotice(
                routePlanJson, placeholderWords, qualityGateProperties);
        String conflictNotice = qualityNotice == null
                ? StreamRouteSupport.conflictBlockNotice(
                        itineraryConflictPort, routePlanJson, composed, qualityGateProperties)
                : null;
        String blockingNotice = qualityNotice != null ? qualityNotice : conflictNotice;
        Long writtenId;
        if (blockingNotice != null) {
            log.info("[ChatRouting][writeback-block] 跳过写回并软提示: sessionId={}, kind={}",
                    sessionId, qualityNotice != null ? "quality" : "conflict");
            answer = answer + "\n" + blockingNotice;
            writtenId = null;
        } else {
            // 5. 写回前最后取消终检（CP-A1）
            (cancellation == null ? TurnCancellation.NOOP : cancellation).throwIfCancelled();
            chunkWriter.run();
            writtenId = writebackSupplier.get();
        }
        // 6. 写回事件发射
        if (routePlanJson != null) {
            think.accept("writeback", writtenId == null
                    ? "行程未写回（质量门/无行程产物）" : "行程已保存（#" + writtenId + "）");
        }
        // 7. 景点名超链接标注（scanOutput 前）
        answer = attractionLinkAnnotator.annotate(answer,
                AttractionLinkAnnotator.candidateNamesOf(composed));
        return new PostResult(answer, writtenId);
    }
}
