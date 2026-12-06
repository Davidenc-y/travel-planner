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

    SupervisorPostProcessor(
            GroundingChecker groundingChecker,
            RagQualityCounters ragQualityCounters,
            ArtifactConflictPort itineraryConflictPort,
            QualityGateProperties qualityGateProperties,
            AttractionLinkAnnotator attractionLinkAnnotator) {
        this.groundingChecker = groundingChecker;
        this.ragQualityCounters = ragQualityCounters;
        this.itineraryConflictPort = itineraryConflictPort;
        this.qualityGateProperties = qualityGateProperties;
        this.attractionLinkAnnotator = attractionLinkAnnotator;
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
            // 欠费（供应商 400+Arrearage，段过滤已识别）=额度类：上抛 40303，用户面得到"充值/切换模型"的明确指引
            String requestId = com.agentic.framework.trace.core.TraceContext.active()
                    ? com.agentic.framework.trace.core.TraceContext.current().requestId : null;
            if (com.travel.domain.agent.support.DegradeMarkers.MODEL_FAILURE_ARREARAGE.equals(
                    com.travel.domain.agent.support.DegradeMarkers.consumeModelFailure(requestId))) {
                log.warn("[ChatRouting][model-outage] 全段降级且命中供应商欠费特征，上抛额度不足: sessionId={}", sessionId);
                throw new com.travel.common.exception.BusinessException(
                        com.travel.common.exception.ErrorCode.MODEL_QUOTA_EXCEEDED.code(),
                        com.travel.common.exception.ErrorCode.MODEL_QUOTA_EXCEEDED.message());
            }
            log.warn("[ChatRouting][model-outage] 全段降级：模型服务不可用，按规划兜底处理: sessionId={}", sessionId);
            think.accept("writeback", "行程未写回（模型服务不可用）");
            return new PostResult(
                    com.travel.domain.agent.support.DegradeMarkers.PLANNING_FALLBACK, null, true);
        }
        // 1. 引用校验 + 未命中标注 + 幻觉计数
        String answer = StreamRouteSupport.annotateGroundingWithCount(
                groundingChecker, composed, rawAnswer, ragQualityCounters);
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
