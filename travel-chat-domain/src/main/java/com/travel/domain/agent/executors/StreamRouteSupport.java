package com.travel.domain.agent.executors;
import com.travel.domain.agent.executors.SupervisorGraphExecutor;
import com.travel.domain.agent.executors.SupervisorStreamExecutor;
import com.travel.domain.agent.executors.AbstractSupervisorExecutor;
import com.travel.domain.agent.executors.DirectAnswerExecutor;
import com.travel.domain.agent.render.SupervisorResponseFormatter;
import com.travel.domain.agent.render.TravelSupervisorResponseRenderer;
import com.travel.domain.agent.render.SupervisorResponseSupport;
import com.travel.domain.agent.render.SectionLabels;
import com.travel.domain.agent.guard.QuotaShortCircuitInterceptor;
import com.travel.domain.agent.guard.RateLimitDegradeInterceptor;
import com.travel.domain.agent.guard.CircuitExemptions;
import com.travel.domain.agent.support.PlanningHeuristics;
import com.travel.domain.agent.support.DestinationContext;
import com.travel.domain.agent.support.DoneKeys;
import com.agentic.framework.core.content.UserFence;
import com.travel.domain.agent.support.DegradeMarkers;
import com.travel.domain.agent.TravelSupervisorAgent;
import com.travel.domain.agent.AbstractReactSubAgent;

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
    public static int countOccurrences(String text, String mark) {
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
        return annotateGroundingWithCount(groundingChecker, composed, answer, ragQualityCounters, java.util.Set.of());
    }

    /** CY-A4：候选∪extraNames 五参重载（台账/历史行程名字注入面；静态工具类，禁注入 bean）。 */
    public static String annotateGroundingWithCount(GroundingChecker groundingChecker,
                                                    String composed, String answer,
                                                    RagQualityCounters ragQualityCounters,
                                                    java.util.Set<String> extraNames) {
        com.travel.domain.agent.render.SupervisorResponseSupport.recordGrounding(groundingChecker, composed, answer);
        String beforeAnnotate = answer;
        String annotatedAnswer = com.travel.domain.agent.render.SupervisorResponseSupport.annotateGrounding(
                groundingChecker, composed, answer, extraNames);
        // S-D2：幻觉标注计数入 Redis metrics 族（RK-13 通道）
        String mark = new com.travel.domain.guard.AttractionGroundingChecker().unknownSourceMark(); // CK-C5：经接口方法取值（框架常量已删）
        int flagged = countOccurrences(annotatedAnswer, mark) - countOccurrences(beforeAnnotate, mark);
        if (flagged > 0 && ragQualityCounters != null) {
            ragQualityCounters.recordHallucinationFlagged(flagged);
        }
        // CY-D6 op b：ground.flagged 观测属性（标注条数；含 0=未标注面）
        if (com.agentic.framework.trace.core.TraceContext.active()) {
            com.agentic.framework.trace.core.TraceContext.current().attribute("ground.flagged", String.valueOf(flagged));
        }
        return annotatedAnswer;
    }

    /**
     * M8-9：把 Supervisor 规划结果按天切片写入当前会话知识。
     *
     * <p>先按 seq 前缀 {@code itin:x:} 删除旧孤儿切片（REFINE/重生成覆盖；CN-B3c 死前缀
     * 替换——旧 {@code itin:<sessionId>:} 与切片实际键 itin:{itineraryId}: / itin:x: 恒不
     * 相交=自删恒空操作；chunkItinerary(...,null) 无行程 id 时新切片即写 itin:x: 面），
     * 再写入新切片；任一步失败仅 WARN（残留旧切片只影响观测，不阻断主流程）。
     * deleteBySeqPrefix 的 sessionId term 保证只清本会话，不误删他会话。</p>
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
            String prefix = "itin:x:"; // CN-B3c：死前缀替换（旧 itin:{sessionId}: 与切片键恒不相交）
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
        // CN-B4b：9 参旧签名保留委托（gate/词表缺省=仅结构门=旧行为语义；回退面）
        return writebackIfEnabled(itineraryWritebackEnabled, itineraryVersionPort, spanCollector,
                intent, userId, sessionId, userInput, routePlanJson, budgetJson,
                java.util.List.of(), null);
    }

    /** CN-B4b 占位判定：name 空白或 ∈ 占位词表（B4a 度量同构口径）。 */
    private static boolean isPlaceholderName(String name, java.util.List<String> placeholderWords) {
        return name == null || name.isBlank()
                || (placeholderWords != null && placeholderWords.contains(name));
    }

    /**
     * CR-B1/E-184②：种子质检律（H1 修复——F-2 写回间歇：中断于尾链中段=routePlan 种子带
     * 占位词/部分产物 → 重试轮短路 → 组装 routePlan 不过质量门 → "跳过写回并软提示" →
     * 行程/锚定/切片全缺但答案正常）。重试轮消费 resumeSeed 前对 routePlan/budgetEstimate
     * 种子跑<b>与首跑同级</b>的质量校验（镜像 writebackQualityGateNotice 判定：
     * routePlanQualityMetrics 有效景点数 &lt; gate.minValidAttractions；budgetEstimate 结构
     * 完整性 totalCost&gt;0），无效键剔除 → 该节点全新执行。其余键直通；gate/词表缺失=
     * fail-open 零行为（与首跑门同口径）；调用面=SupervisorRouteHandler 双分支（唯一咽喉，
     * 阻塞 ResumeBinding+流式 resumeSeed 双消费源前置）。
     */
    public static java.util.Map<String, String> filterSeedByQuality(
            java.util.Map<String, String> seed,
            java.util.List<String> placeholderWords,
            com.travel.domain.config.QualityGateProperties gate) {
        if (seed == null || seed.isEmpty() || gate == null) {
            return seed; // gate 缺失=fail-open 零行为（与首跑门同口径）
        }
        java.util.Map<String, String> filtered = new java.util.LinkedHashMap<>(seed);
        String routePlan = filtered.get("routePlan");
        if (routePlan != null) {
            var m = com.travel.domain.agent.render.SupervisorResponseSupport
                    .routePlanQualityMetrics(routePlan, placeholderWords);
            if (m.validAttractionCount() < gate.getMinValidAttractions()) {
                filtered.remove("routePlan"); // 带病种子剔除→routePlan 节点重跑（H1 复现位修复）
            }
        }
        String budgetEstimate = filtered.get("budgetEstimate");
        if (budgetEstimate != null) {
            try {
                com.fasterxml.jackson.databind.JsonNode root =
                        com.travel.common.util.JsonUtils.getMapper().readTree(budgetEstimate);
                if (root.path("totalCost").asDouble(0.0) <= 0.0) {
                    filtered.remove("budgetEstimate"); // 零/缺总预算=结构不完整→重跑
                }
            } catch (Exception seedParseFailure) {
                filtered.remove("budgetEstimate"); // 非 JSON 种子=坏结构→重跑
            }
        }
        return filtered;
    }

    /**
     * CX 实弹修正（2026-12-07）：全段降级判定——终答去掉段落标题行与降级占位后无任何正文。
     * 实弹（模型服务欠费）：四路子代理调用全部失败，异常文本被 NodeOutputDegradeFilter 换成占位后，
     * 终答仍是"四段占位"且被当作成功回答（SUCCESS/fallback=false），并追加"有效景点不足，建议更换城市"
     * 的误导性软提示。包级可见=单测直连。
     */
    public static boolean isFullyDegraded(String answer) {
        if (answer == null || answer.isBlank()
                || !answer.contains(com.travel.domain.agent.support.DegradeMarkers.DEGRADED_PLACEHOLDER)) {
            return false;
        }
        for (String rawLine : answer.split("\\R")) {
            String line = rawLine.strip();
            if (line.isEmpty()
                    || line.contains(com.travel.domain.agent.support.DegradeMarkers.DEGRADED_PLACEHOLDER)
                    || line.matches("【[^】]*】[：:]?")) {
                continue;
            }
            return false;
        }
        return true;
    }

    /**
     * CN-B4b：写回质量门软提示文案（覆盖率不足；CI-B4 disclose 样式——调用方追加到响应
     * 尾部）。过门=null。gate=null=回退面恒 null。
     */
    public static String writebackQualityGateNotice(String routePlanJson,
                                                    java.util.List<String> placeholderWords,
                                                    com.travel.domain.config.QualityGateProperties gate) {
        if (gate == null) {
            return null;
        }
        var m = com.travel.domain.agent.render.SupervisorResponseSupport.routePlanQualityMetrics(routePlanJson, placeholderWords);
        if (m.validAttractionCount() < gate.getMinValidAttractions()) {
            return "本次有效景点不足（仅 " + m.validAttractionCount()
                    + " 个），暂未保存为正式行程。建议更换城市或减少天数后重试";
        }
        return null;
    }

    /** CN-B4b：质量门占位占比判定（分母=全部 attractions；全零结构面已由结构门拦截）。 */
    private static boolean placeholderRatioExceeded(
            com.travel.domain.agent.render.SupervisorResponseSupport.RoutePlanQualityMetrics m,
            com.travel.domain.config.QualityGateProperties gate) {
        int total = m.validAttractionCount() + m.placeholderCount();
        return total > 0
                && (double) m.placeholderCount() / total > gate.getMaxPlaceholderRatio();
    }

    /** CN-B4c：ERROR 冲突阻断规则族（ItineraryConflictValidator 产出 rule 字面）。 */
    private static final java.util.Set<String> BLOCKING_CONFLICT_RULES =
            java.util.Set.of("DurationCapacity", "OpenHours", "TimeOverlap");

    /** CN-B4c：ERROR 冲突阻断软提示文案（02 逐字）。 */
    public static final String CONFLICT_BLOCK_NOTICE =
            "检测到行程安排冲突（如单日安排过满），已暂缓保存";

    /**
     * CN-B4c：ERROR 冲突阻断判定（P1-03 用户裁决硬阻断面）——gate 开（errorConflictBlock
     * 默认 true）且 validateConflicts 产出 severity=ERROR 且 rule∈阻断族 → 返回软提示文案；
     * 其余（回退键 false/无 ERROR/端口缺失 null/解析失败 null）=放行 null。
     */
    public static String conflictBlockNotice(ArtifactConflictPort conflictPort,
                                             String routePlanJson, String composed,
                                             com.travel.domain.config.QualityGateProperties gate) {
        if (gate == null || !gate.isErrorConflictBlock()) {
            return null;
        }
        java.util.List<java.util.Map<String, String>> violations =
                com.travel.domain.agent.render.SupervisorResponseSupport.validateConflicts(conflictPort, routePlanJson, composed);
        if (violations == null || violations.isEmpty()) {
            return null;
        }
        for (java.util.Map<String, String> v : violations) {
            if ("ERROR".equals(v.get("severity")) && v.get("rule") != null
                    && BLOCKING_CONFLICT_RULES.contains(v.get("rule"))) {
                return CONFLICT_BLOCK_NOTICE;
            }
        }
        return null;
    }

    /** CN-B4b：11 参门面（词表+gate；缺省=旧语义）。 */
    public static Long writebackIfEnabled(boolean itineraryWritebackEnabled,
                                          ArtifactSyncPort itineraryVersionPort,
                                          SpanCollector spanCollector,
                                          ChatIntent intent, Long userId, String sessionId,
                                          String userInput, String routePlanJson, String budgetJson,
                                          java.util.List<String> placeholderWords,
                                          com.travel.domain.config.QualityGateProperties gate) {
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
        if (!com.travel.domain.agent.render.SupervisorResponseSupport.isWellFormedRoutePlan(routePlanJson)) {
            log.warn(
                    "[ItineraryWriteback] 跳过回写（routePlan 未过质量门: days 空或 attractions 全空，退化内容不建版）: "
                            + "sessionId={}, intent={}", sessionId, intent);
            return null;
        }
        // CN-B4b：写回质量门三条件（结构面之上——有效景点下限+占位占比上限；committed
        // 2/0.5 修复态，回退键 0/1.0=旧行为；占位判定=B4a 词表）。gate=null=旧语义直通。
        if (gate != null) {
            var m = com.travel.domain.agent.render.SupervisorResponseSupport.routePlanQualityMetrics(routePlanJson, placeholderWords);
            if (m.validAttractionCount() < gate.getMinValidAttractions()
                    || placeholderRatioExceeded(m, gate)) {
                log.warn("[ItineraryWriteback] 跳过回写（质量门: 有效景点={} 阈值={} 占位={} 占比阈值={}）: "
                                + "sessionId={}, intent={}", m.validAttractionCount(),
                        gate.getMinValidAttractions(), m.placeholderCount(),
                        gate.getMaxPlaceholderRatio(), sessionId, intent);
                return null;
            }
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
                com.travel.domain.agent.render.SupervisorResponseSupport.recordChatConflict(
                        itineraryConflictPort, routePlanJson, composed);
        if (violations == null || violations.isEmpty() || !discloseConflicts) {
            return responseText;
        }
        return responseText + "\n\n提示：检测到 " + violations.size()
                + " 处行程安排冲突（如某天安排过满），建议核实或精简。";
    }
}
