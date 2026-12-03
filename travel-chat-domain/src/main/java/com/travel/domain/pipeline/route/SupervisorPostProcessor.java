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

    record PostResult(String answer, Long writtenItineraryId) {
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
