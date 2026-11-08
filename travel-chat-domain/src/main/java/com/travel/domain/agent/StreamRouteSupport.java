package com.travel.domain.agent;

import com.travel.common.config.ChatIntent;
import com.travel.common.trace.SpanCollector;
import com.agentic.framework.workflow.support.GroundingChecker;
import com.travel.domain.workflow.ArtifactConflictPort;
import com.travel.domain.workflow.ArtifactSyncPort;
import com.travel.memory.knowledge.RagQualityCounters;
import lombok.extern.slf4j.Slf4j;
import com.travel.domain.memory.SessionContextChunker;
import com.travel.domain.memory.SessionKnowledgeWriter;

/**
 * AA-7：流式/阻塞路由共用的"标注/幻觉计数/回写组装"静态方法集。
 *
 * <p>拆分自 {@code ChatRoutingStep}（Z-4e 后 561 行）——route() 阻塞 default 分支与
 * routeStream() 图流分支此前各持一份同构段（S-D1 标注+S-D2 计数+M8-9 切片+M13-2 回写），
 * 本类以静态方法集收敛；方法体自原位<b>逐字搬运</b>（仅 this.X 依赖改参数注入，
 * 注释/日志/异常语义零变），ChatRoutingStep 保留同名薄委托（调用点行为零变）。</p>
 */
@Slf4j
public final class StreamRouteSupport {

    private StreamRouteSupport() {
    }

    /** S-D2 计数依赖（原 ChatRoutingStep 私有工具逐字搬运）。 */
    static int countOccurrences(String text, String mark) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int count = 0, idx = 0;
        while ((idx = text.indexOf(mark, idx)) >= 0) {
            count++;
            idx += mark.length();
        }
        return count;
    }

    /**
     * M8-2 引用校验观测 + S-D1 strict-attraction 未命中标注 + S-D2 幻觉标注计数
     * （route() 与 routeStream() 图流分支共用段逐字合并；返回标注后全文）。
     */
    public static String annotateGroundingWithCount(GroundingChecker groundingChecker,
                                                    String composed, String answer,
                                                    RagQualityCounters ragQualityCounters) {
        SupervisorResponseSupport.recordGrounding(groundingChecker, composed, answer);
        String beforeAnnotate = answer;
        String annotatedAnswer = SupervisorResponseSupport.annotateGrounding(
                groundingChecker, composed, answer);
        // S-D2：幻觉标注计数入 Redis metrics 族（RK-13 通道）
        String mark = new com.travel.domain.guard.AttractionGroundingChecker().unknownSourceMark(); // CK-C5：经接口方法取值（框架常量已删）
        int flagged = countOccurrences(annotatedAnswer, mark) - countOccurrences(beforeAnnotate, mark);
        if (flagged > 0 && ragQualityCounters != null) {
            ragQualityCounters.recordHallucinationFlagged(flagged);
        }
        return annotatedAnswer;
    }

    /**
     * M8-9：把 Supervisor 规划结果按天切片写入当前会话知识。
     *
     * <p>先按 seq 前缀 {@code itin:<sessionId>:} 删除旧版本（REFINE/重生成覆盖），
     * 再写入新切片；任一步失败仅 WARN（残留旧切片只影响观测，不阻断主流程）。</p>
     */
    public static void writeItineraryChunks(SessionKnowledgeWriter sessionKnowledgeWriter,
                                            SessionContextChunker sessionContextChunker,
                                            String sessionId, String routePlanJson) {
        if (sessionId == null || sessionId.isBlank()
                || routePlanJson == null || routePlanJson.isBlank()) {
            return;
        }
        try {
            String trimmed = routePlanJson.trim();
            // state 的 routePlan 是 {"days":[...]}；chunkItinerary 期望 {"routePlan": {...}}
            String itineraryJson = trimmed.startsWith("{") && trimmed.contains("\"days\"")
                    ? "{\"routePlan\":" + trimmed + "}" : trimmed;
            String prefix = "itin:" + sessionId + ":";
            sessionKnowledgeWriter.deleteBySeqPrefix(sessionId, prefix);
            sessionKnowledgeWriter.writeAsync(sessionId,
                    sessionContextChunker.chunkItinerary(sessionId, itineraryJson, null));
            log.info(
                    "[ChatRouting] itinerary_day 切片已写入会话知识: sessionId={}", sessionId);
        } catch (Exception e) {
            log.warn(
                    "[ChatRouting] itinerary_day 切片写入失败（不影响主流程）: sessionId={}, error={}",
                    sessionId, e.getMessage());
        }
    }

    /** M13-2：聊天规划/REFINE 结果同步为行程资产（create-on-chat / REFINE 回写建版）。
     *  仅观测/资产层变化，不参与回答组装；失败静默降级。 */
    public static Long writebackIfEnabled(boolean itineraryWritebackEnabled,
                                          ArtifactSyncPort itineraryVersionPort,
                                          SpanCollector spanCollector,
                                          ChatIntent intent, Long userId, String sessionId,
                                          String userInput, String routePlanJson, String budgetJson) {
        final Long[] writtenIdHolder = {null}; // M23（P-D）：lambda 内赋值用数组持有
        if (!itineraryWritebackEnabled || itineraryVersionPort == null
                || intent != ChatIntent.PLANNING && intent != ChatIntent.REFINE
                        && intent != ChatIntent.PRECISE_CONSTRAINT) {
            // CM-F3：PRECISE_CONSTRAINT 入写回面——证据门在端口侧（B2b 同词表判定；
            // 无证据=端口返回 empty=零写回，「推荐3个4.5分以上」筛选语义不建版）
            return null;
        }
        if (routePlanJson == null || routePlanJson.isBlank()) {
            // M20-1：不再静默——2026-09-06 实证 REFINE 因图流输出丢失而无声跳过建版，
            // 用户仅在详情页发现"少了一个版本"。WARN 暴露原因供诊断。
            log.warn(
                    "[ItineraryWriteback] 跳过回写（routePlan 为空，图流子Agent 输出未合并或走了直答兜底）: "
                            + "sessionId={}, intent={}, answer将不建版", sessionId, intent);
            return null;
        }
        // BZ-3a 守卫②：建版前质量门——退化内容（days 空或 attractions 全空）不建版 skip+WARN
        // （L-1 遗留：降级轮退化内容曾入库成版；正常内容零误伤=days+attractions 全在才过）
        if (!SupervisorResponseSupport.isWellFormedRoutePlan(routePlanJson)) {
            log.warn(
                    "[ItineraryWriteback] 跳过回写（routePlan 未过质量门: days 空或 attractions 全空，退化内容不建版）: "
                            + "sessionId={}, intent={}", sessionId, intent);
            return null;
        }
        // S-B6c：回写桥 span（requestId 取自既有 TraceContext 同线程读——不新增 ThreadLocal）
        String rid = com.agentic.framework.trace.core.TraceContext.active()
                ? com.agentic.framework.trace.core.TraceContext.current().requestId : null;
        SpanCollector.Span wbSpan = rid == null ? null : spanCollector.startSpan(rid, "writeback", "bridge");
        try {
            // CM-B2b：7 参带意图重载（intent 直传；clientRequestId=null=原 5 参默认语义保留）
            java.util.Optional<Long> itineraryId = itineraryVersionPort.syncAfterPlanning(
                    userId, sessionId, userInput, routePlanJson, budgetJson, null, intent);
            itineraryId.ifPresent(id -> {
                writtenIdHolder[0] = id;
                log.info(
                        "[ItineraryWriteback] 行程资产已同步: itineraryId={}, sessionId={}, intent={}",
                        id, sessionId, intent);
            });
            if (wbSpan != null) {
                spanCollector.endSpan(rid, wbSpan, "ok",
                        java.util.Map.of("written", itineraryId.isPresent(),
                                "itineraryId", itineraryId.orElse(-1L)));
            }
        } catch (Exception e) {
            if (wbSpan != null) {
                spanCollector.endSpan(rid, wbSpan, "error",
                        java.util.Map.of("error", String.valueOf(e.getMessage())));
            }
            log.warn(
                    "[ItineraryWriteback] 同步失败（不影响主流程）: sessionId={}, error={}",
                    sessionId, e.getMessage());
        }
        return writtenIdHolder[0];
    }

    /**
     * M9-4：规划成功后做观测级冲突校验（只写 trace，不阻断、不重试）。
     * CI-B4（CH E2E D2）：disclose=true 且违规非空时在 responseText 尾部追加一行冲突软提示
     * 并返回；false=返回 responseText 原样（逐字节等价，回退键）。
     * <p>签名适配披露：方案原文假定附加面=composed 本身，代码实况 composed=含候选标注的
     * 组合输入（校验源，{@link SupervisorResponseSupport#validateConflicts} 从中提取候选），
     * ≠最终响应文本（附加面），故增参 responseText 分离两文本面；观测语义
     * （recordChatConflict trace+INFO）不变。</p>
     */
    public static String observeConflictIfEnabled(boolean conflictObserveEnabled,
                                                  ArtifactConflictPort itineraryConflictPort,
                                                  String composed, String routePlanJson,
                                                  String responseText, boolean discloseConflicts) {
        if (!conflictObserveEnabled || itineraryConflictPort == null) {
            return responseText;
        }
        java.util.List<java.util.Map<String, String>> violations =
                SupervisorResponseSupport.recordChatConflict(
                        itineraryConflictPort, routePlanJson, composed);
        if (violations == null || violations.isEmpty() || !discloseConflicts) {
            return responseText;
        }
        return responseText + "\n\n提示：检测到 " + violations.size()
                + " 处行程安排冲突（如某天安排过满），建议核实或精简。";
    }
}
