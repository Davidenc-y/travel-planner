package com.travel.domain.agent.render;
import com.travel.domain.agent.executors.SupervisorGraphExecutor;
import com.travel.domain.agent.executors.SupervisorStreamExecutor;
import com.travel.domain.agent.executors.AbstractSupervisorExecutor;
import com.travel.domain.agent.executors.DirectAnswerExecutor;
import com.travel.domain.agent.executors.StreamRouteSupport;
import com.travel.domain.agent.render.SupervisorResponseFormatter;
import com.travel.domain.agent.render.TravelSupervisorResponseRenderer;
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

import com.agentic.framework.workflow.supervisor.IntentHeuristics;
import com.travel.common.prompt.Markers;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.travel.common.util.AgentOutputUtils;
import com.agentic.framework.core.util.JsonOps;
import com.travel.domain.workflow.ArtifactConflictPort;
import com.agentic.framework.workflow.support.GroundingChecker;
import com.agentic.framework.trace.core.TraceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.AssistantMessage;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * M6-58/T9 Step4：Supervisor 最终回答组装与状态文本工具（从 TravelSupervisorAgent 迁出）。
 *
 * <p>纯静态、零状态；被阻塞/图流执行器与门面共用。行为与迁移前逐字节等价：
 * F23 D1 安全文本提取（Optional/AssistantMessage/String 解包）、
 * F84 GraphResponse 防泄漏置空、M3-2/P2-10 state key 分派排版、
 * M6-56/T5 代码围栏去除（AgentOutputUtils）均原样保留。</p>
 */
@Slf4j
public final class SupervisorResponseSupport {

    private SupervisorResponseSupport() {
    }

    private static volatile com.agentic.framework.core.content.PromptEchoFilter echoFilter =
            com.agentic.framework.core.content.PromptEchoFilter.NOOP;

    /** CY-A2：安装提示词回显过滤器（由配置类在单例实例化后调用；null=恢复 NOOP）。 */
    public static void installPromptEchoFilter(com.agentic.framework.core.content.PromptEchoFilter filter) {
        echoFilter = filter == null ? com.agentic.framework.core.content.PromptEchoFilter.NOOP : filter;
    }

    /** CY-A2：段落归一——按 outputKey 期望的 JSON 形态提取（提取结果形态不符=保持原文），再过回显过滤。 */
    static String normalizeSectionText(String key, String text) {
        com.agentic.framework.core.content.StructuredOutputExtractor.Kind want =
                "attractions".equals(key) ? com.agentic.framework.core.content.StructuredOutputExtractor.Kind.ARRAY
                        : com.agentic.framework.core.content.StructuredOutputExtractor.Kind.OBJECT;
        com.agentic.framework.core.content.StructuredOutputExtractor.Result r =
                com.agentic.framework.core.content.StructuredOutputExtractor.extract(text);
        // CY-D6 op b：抢救面观测（salvaged=原文除 JSON 外还有被丢弃内容；段落键逗号拼接累积）
        if (r.salvaged() && TraceContext.active()) {
            TraceContext.Holder cur = TraceContext.current();
            String prev = cur.attributes.get("output.salvaged");
            cur.attribute("output.salvaged", prev == null ? key : prev + "," + key);
        }
        String normalized = r.present() && r.kind() == want ? r.json() : text;
        return echoFilter.filter(normalized);
    }

    /**
     * 将最终 state 中的子 Agent 输出组装为面向用户的行程规划回答。
     *
     * <p>顺序：偏好分析 → 推荐景点 → 每日行程 → 预算估算；缺失段落自动跳过；
     * 全部缺失时回退 messages 中最后一条非路由 AssistantMessage，
     * 仍为空则返回友好提示。</p>
     */
    public static String buildFinalResponse(OverAllState state) {
        return buildFinalResponse(state, null);
    }

    /**
     * BX-1c（F-2）：带段落过滤的组装过载——sectionFilter 逐段应用（四子代理段
     * cleaned 与 lastMeaningfulMessage fallback 双分支均过滤），null=恒等
     * （既有测试锚零破坏）。语义=BU-2 空结构降级：模型异常文本（E-120 vendor
     * 吞噬形态 "Exception: ..."）替换为降级占位符，原始异常文本零入库零复入历史。
     */
    public static String buildFinalResponse(OverAllState state,
                                            java.util.function.UnaryOperator<String> sectionFilter) {
        // BZ-1d（R2-3/R3-2）：组合委托框架 ResponseAssembler——公共静态面逐字节冻结。
        // 段管线（strip→filter→键控 format）保留业务 supplier：键控格式化必须后于过滤
        // （SupervisorResponseFormatter 非恒等，换序=退化轮字节漂移，E-127）——故框架
        // filter 钩子由本消费者传 null（钩子面由 SPI 测试锚定），M3-2/P2-10 语义原样。
        // CV-G5 C2：段标题改 SectionLabels 单源（travel.chat.response.section-labels；码内四字面 retired）
        List<com.agentic.framework.core.content.ResponseAssembler.Section> sections = List.of(
                section("preference", SectionLabels.get("preference"), state, sectionFilter),
                section("attractions", SectionLabels.get("attractions"), state, sectionFilter),
                section("routePlan", SectionLabels.get("routePlan"), state, sectionFilter),
                section("budgetEstimate", SectionLabels.get("budgetEstimate"), state, sectionFilter));
        String assembled = com.agentic.framework.core.content.ResponseAssembler.assemble(sections, null, null);
        if (assembled != null) {
            return assembled;
        }
        String fallback = lastMeaningfulMessage(state);
        if (sectionFilter != null) {
            String filtered = sectionFilter.apply(fallback);
            fallback = filtered == null ? "" : filtered;
        }
        return fallback.isBlank() ? com.travel.domain.agent.support.DegradeMarkers.PLANNING_FALLBACK : fallback;
    }

    /** BZ-1d：段供给——strip→filter→键控 format→空白判 null（原 addSection 管线收敛为 supplier）。 */
    private static com.agentic.framework.core.content.ResponseAssembler.Section section(
            String key, String title, OverAllState state,
            java.util.function.UnaryOperator<String> sectionFilter) {
        return new com.agentic.framework.core.content.ResponseAssembler.Section(key, title, () -> {
            String text = toText(state.value(key));
            if (text == null || text.isBlank()) {
                return null;
            }
            String cleaned = AgentOutputUtils.stripCodeFence(text);
            cleaned = normalizeSectionText(key, cleaned);
            if (sectionFilter != null) {
                String filtered = sectionFilter.apply(cleaned);
                cleaned = filtered == null ? "" : filtered;
            }
            if (cleaned.isBlank()) {
                return null;
            }
            String formatted = com.travel.domain.agent.render.SupervisorResponseFormatter.format(key, cleaned);
            return formatted != null ? formatted : cleaned;
        });
    }

    /**
     * 安全提取 outputKey 文本：递归解包 {@link Optional}，兼容
     * {@link AssistantMessage} / {@link String}（复用 TravelWorkflowBuilder 已验证模式，
     * F23 D1 修复）。防御值为 Map/其他类型时退化 toString，避免下游强转崩坏。
     */
    public static String toText(Object value) {
        if (value == null) return "";
        if (value instanceof Optional<?> opt) return toText(opt.orElse(null));
        if (value instanceof String s) return s;
        if (value instanceof AssistantMessage am) return am.getText();
        // F84：框架内部 GraphResponse 对象（如某轮子 Agent 输出异常时被写入 state）
        // toString 为 "com.alibaba.cloud.ai.graph.GraphResponse@hex"，泄漏进用户回答。
        // 该对象无可读文本，直接置空跳过对应段落。
        if (value instanceof com.alibaba.cloud.ai.graph.GraphResponse) return "";
        return value.toString();
    }

    /** 回退：取 messages 中最后一条非路由决策的 AssistantMessage。 */
    private static String lastMeaningfulMessage(OverAllState state) {
        Object messages = state.value("messages").orElse(null);
        if (messages instanceof List<?> list) {
            for (int i = list.size() - 1; i >= 0; i--) {
                Object m = list.get(i);
                if (!(m instanceof AssistantMessage am)) {
                    continue;
                }
                String text = am.getText();
                if (text == null || text.isBlank()) {
                    continue;
                }
                if (IntentHeuristics.looksLikeRoutingDecision(text)) {
                    continue;
                }
                return text;
            }
        }
        return "";
    }

    public static int textLen(OverAllState state, String key) {
        String t = toText(state.value(key));
        return t != null ? t.length() : 0;
    }

    /** F66：四个子 Agent 输出键是否至少有一个非空（判断是否真正走了规划流程） 

     * M20-1：routePlan 抢救回退——outputKey 合并失败（典型：并行派发，M9-3a 框架问题域，
     * 2026-09-06 REFINE 实证：子 Agent 已执行但父 state 各段落全空）时，从 messages
     * 尾部向前找含行程结构的助手消息并提取 JSON。找不到返回 null（调用方保持原语义）。
     */
    public static String salvageRoutePlan(OverAllState state) {
        if (state == null) {
            return null;
        }
        Object messages = state.value("messages").orElse(null);
        if (!(messages instanceof List<?> list)) {
            return null;
        }
        for (int i = list.size() - 1; i >= 0; i--) {
            Object item = list.get(i);
            String text = null;
            if (item instanceof org.springframework.ai.chat.messages.AssistantMessage am) {
                text = am.getText();
            } else if (item instanceof String str) {
                text = str;
            }
            if (text == null || text.isBlank() || !text.contains("\"days\"")) {
                continue;
            }
            String json = com.travel.common.util.AgentOutputUtils.extractJson(text);
            if (json != null && json.contains("\"days\"")) {
                return json;
            }
        }
        return null;
    }

    /**
     * BZ-3a（R4-6 去重宿主）：routePlan 终取三消费点一处闭环——toText 直取→blank 判→
     * salvage 抢救→WARN 日志四步合一（原 Graph/Stream 两执行器同构五行块收敛）；
     * 抢救产物过建版质量门（days&gt;0 且 attractions 非空），退化内容 skip+WARN 返回 null
     * （L-1 遗留：降级轮退化内容不再建版）。
     */
    public static String resolveRoutePlanJson(OverAllState state) {
        if (state == null) {
            return null;
        }
        String routePlanJson = toText(state.value("routePlan"));
        if (routePlanJson != null && !routePlanJson.isBlank()) {
            return routePlanJson;
        }
        String salvaged = salvageRoutePlan(state);
        if (salvaged == null) {
            return null;
        }
        if (!isWellFormedRoutePlan(salvaged)) {
            log.warn("[Supervisor] routePlan 抢救产物未过质量门（days 空或 attractions 全空），跳过: len={}",
                    salvaged.length());
            return null;
        }
        log.warn("[Supervisor] routePlan outputKey 为空，已从 messages 抢救回退（长度={}）", salvaged.length());
        return salvaged;
    }

    /** BZ-3a：routePlan 建版质量门——days 数组非空且至少一个 day 的 attractions 非空；
     * 解析失败/缺结构=退化（false）。attractions 层级=day 内（SessionContextChunker 同构）。 */
    public static boolean isWellFormedRoutePlan(String routePlanJson) {
        if (routePlanJson == null || routePlanJson.isBlank()) {
            return false;
        }
        try {
            com.fasterxml.jackson.databind.JsonNode root =
                    com.travel.common.util.JsonUtils.getMapper().readTree(routePlanJson);
            com.fasterxml.jackson.databind.JsonNode days = root.path("days");
            if (!days.isArray() || days.isEmpty()) {
                return false;
            }
            for (com.fasterxml.jackson.databind.JsonNode day : days) {
                com.fasterxml.jackson.databind.JsonNode attractions = day.path("attractions");
                if (attractions.isArray() && !attractions.isEmpty()) {
                    return true;
                }
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    /** CN-B4a：routePlan 质量度量（B4b 质量门三条件与软提示文案的数据面）。 */
    public record RoutePlanQualityMetrics(
            int placeholderCount,
            int validAttractionCount,
            int totalDays,
            int daysWithValidAttraction) {
    }

    /**
     * CN-B4a：解析 routePlan 质量度量——占位=景点 name ∈ placeholderWords（词表由调用方
     * 从 ChatWordLists.getQualityGate().getPlaceholderWords() 传入——static 面参数传入
     * 先例同 annotateGroundingWithCount；空名按占位计，披露）。解析失败=全零度量
     * （totalDays=0，调用方按 validAttractionCount 门判定安全降级）。
     */
    public static RoutePlanQualityMetrics routePlanQualityMetrics(
            String routePlanJson, java.util.List<String> placeholderWords) {
        if (routePlanJson == null || routePlanJson.isBlank()) {
            return new RoutePlanQualityMetrics(0, 0, 0, 0);
        }
        try {
            com.fasterxml.jackson.databind.JsonNode root =
                    com.travel.common.util.JsonUtils.getMapper().readTree(routePlanJson);
            com.fasterxml.jackson.databind.JsonNode days = root.path("days");
            if (!days.isArray()) {
                return new RoutePlanQualityMetrics(0, 0, 0, 0);
            }
            int placeholder = 0;
            int valid = 0;
            int daysWithValid = 0;
            for (com.fasterxml.jackson.databind.JsonNode day : days) {
                com.fasterxml.jackson.databind.JsonNode attractions = day.path("attractions");
                boolean dayHasValid = false;
                if (attractions.isArray()) {
                    for (com.fasterxml.jackson.databind.JsonNode a : attractions) {
                        String name = a.path("name").asText("");
                        boolean isPlaceholder = name.isBlank()
                                || (placeholderWords != null && placeholderWords.contains(name));
                        if (isPlaceholder) {
                            placeholder++;
                        } else {
                            valid++;
                            dayHasValid = true;
                        }
                    }
                }
                if (dayHasValid) {
                    daysWithValid++;
                }
            }
            return new RoutePlanQualityMetrics(placeholder, valid, days.size(), daysWithValid);
        } catch (Exception e) {
            return new RoutePlanQualityMetrics(0, 0, 0, 0);
        }
    }

    public static boolean hasSectionOutput(OverAllState state) {
        return !toText(state.value("preference")).isBlank()
                || !toText(state.value("attractions")).isBlank()
                || !toText(state.value("routePlan")).isBlank()
                || !toText(state.value("budgetEstimate")).isBlank();
    }

    /**
     * M8-2：生成端引用校验（Grounding Check）——组装回答后调用，结果写 TraceContext。
     *
     * <p>候选名从组合输入（含【知识库检索候选景点】JSON）提取，输出名从最终回答的
     * 【推荐景点】段落提取；候选为空/输出不可解析时跳过（观测模式，不阻断回答）。
     * 本方法在调用线程执行（SupervisorGraphExecutor 的 future.get() 返回后），
     * TraceContext ThreadLocal 可用。</p>
     

     * S-D1：未命中标注桥——与 recordGrounding 同源候选提取（composed 知识库候选 JSON），
     * 对"推荐景点"段（缺失则全文）做 strict-attraction 行级标注，返回标注后全文。
     * 观测模式不阻断：checker 空候选/开关关 → 原样返回。
     */
    public static String annotateGrounding(GroundingChecker checker,
                                           String composed, String response) {
        return annotateGrounding(checker, composed, response, null);
    }

    /** CY-A4：候选集=composed 提取 ∪ extraNames（null=空集）；并集为空才原样返回。 */
    public static String annotateGrounding(GroundingChecker checker,
                                           String composed, String response, java.util.Set<String> extraNames) {
        if (checker == null || response == null || response.isBlank()) {
            return response;
        }
        Set<String> candidates = extractCandidateNames(composed);
        if (extraNames != null && !extraNames.isEmpty()) {
            Set<String> union = new LinkedHashSet<>(candidates);
            union.addAll(extraNames);
            candidates = union;
        }
        if (candidates.isEmpty()) {
            return response;
        }
        String attractionsText = extractSection(response, "推荐景点");
        if (attractionsText == null) {
            String marked = checker.annotate(candidates, response);
            return marked == null ? response : marked;
        }
        String marked = checker.annotate(candidates, attractionsText);
        if (marked == null || marked.equals(attractionsText)) {
            return response;
        }
        return response.replace(attractionsText, marked);
    }

    public static void recordGrounding(GroundingChecker checker,
                                       String composed, String response) {
        if (checker == null || !TraceContext.active()) {
            return;
        }
        Set<String> candidates = extractCandidateNames(composed);
        if (candidates.isEmpty()) {
            return;
        }
        String attractionsText = extractSection(response, "推荐景点");
        if (attractionsText == null) {
            attractionsText = response;
        }
        // M8-7：改为 checkText——真实回答是 SupervisorResponseFormatter 渲染的
        // 编号列表（如 "1. 宽窄巷子（文化·…）"），原 check 只能解析 JSON 数组，
        // 导致观测静默跳过（groundingRate 从未落库）。
        GroundingChecker.GroundingReport report =
                checker.checkText(candidates, attractionsText);
        if (report == null || !report.checked()) {
            return;
        }
        TraceContext.Holder holder = TraceContext.current();
        holder.groundingRate = report.rate();
        holder.groundingUnmatched = JsonOps.toJson(report.unmatchedNames());
        // CY-D6 op b：ground.matched/total 观测属性
        holder.attribute("ground.matched", String.valueOf(report.matched()));
        holder.attribute("ground.total", String.valueOf(report.total()));
        log.info("[Grounding] rate={} ({}/{}), unmatched={}",
                String.format("%.2f", report.rate()), report.matched(), report.total(),
                report.unmatchedNames());
    }

    /**
     * M8-6：REFINE 保留性校验（观测）——原行程景点集 vs 新输出景点集，静默丢失率写 trace。
     *
     * <p>原行程名从会话知识 itinerary_day 切片提取，新输出名从回答【推荐景点】段提取；
     * 结果仅记录（retentionRate + lost），为未来升级为完整调解 loop 提供数据依据。</p>
     */
    public static void recordRetention(GroundingChecker checker,
                                       List<Map<String, Object>> sessionHits,
                                       String response) {
        if (checker == null || !TraceContext.active()
                || sessionHits == null || sessionHits.isEmpty()) {
            return;
        }
        Set<String> previous = extractPreviousAttractionNames(checker, sessionHits);
        if (previous.isEmpty()) {
            return;
        }
        String attractionsText = extractSection(response, "推荐景点");
        if (attractionsText == null) {
            attractionsText = response;
        }
        List<String> extracted = com.travel.domain.guard.AttractionGroundingChecker.extractNamesFromText(attractionsText,
                checker.skipPrefixes()); // CK-C5：裸构造改注入实例面（G-28；checker 参数已在签名）
        Set<String> newNames = extracted == null ? Set.of() : new LinkedHashSet<>(extracted);
        GroundingChecker.RetentionReport report =
                checker.checkRetention(previous, newNames);
        if (report == null) {
            return;
        }
        TraceContext.Holder holder = TraceContext.current();
        holder.retentionRate = report.rate();
        holder.retentionLost = JsonOps.toJson(report.lostNames());
        log.info("[Retention] rate={} ({}/{}), lost={}",
                String.format("%.2f", report.rate()), report.kept(), report.total(),
                report.lostNames());
    }

    /**
     * M9-4：聊天规划路径冲突观测（复用 grounding 观测级先行模式）。
     *
     * <p>routePlan 存在且开关开启时经 {@link ArtifactConflictPort} 校验，
     * 违规列表写 TraceContext.chatConflictViolations（随 t_agent_trace 落库）；
     * 不阻断、不重试。输入缺失/解析失败/端口异常一律静默跳过。
     * CI-B4：校验面拆出 {@link #validateConflicts}（纯函数供披露复用），本方法
     * 保持原语义（trace+INFO）并改返违规列表（null/空=无冲突或跳过）。</p>
     */
    public static List<Map<String, String>> recordChatConflict(ArtifactConflictPort conflictPort,
                                                               String routePlanJson, String composed) {
        if (conflictPort == null || !TraceContext.active()) {
            return null;
        }
        List<Map<String, String>> violations = validateConflicts(conflictPort, routePlanJson, composed);
        if (violations == null || violations.isEmpty()) {
            return violations;
        }
        TraceContext.current().chatConflictViolations = JsonOps.toJson(violations);
        log.info("[ChatConflict] 观测到 {} 条冲突: {}", violations.size(),
                JsonOps.toJson(violations));
        return violations;
    }

    /**
     * CI-B4：纯校验面（候选提取+端口校验；trace 零触碰）。null=输入缺失/解析失败/
     * 端口异常；空列表=无冲突。供 {@link #recordChatConflict} 与披露面共用。
     */
    public static List<Map<String, String>> validateConflicts(ArtifactConflictPort conflictPort,
                                                              String routePlanJson, String composed) {
        if (conflictPort == null) {
            return null;
        }
        if (routePlanJson == null || routePlanJson.isBlank()) {
            return null;
        }
        String candidatesJson = extractCandidatesJson(composed);
        if (candidatesJson == null || candidatesJson.isBlank()) {
            return null;
        }
        try {
            return conflictPort.validate(routePlanJson, candidatesJson);
        } catch (Exception e) {
            log.warn("[ChatConflict] 观测写入失败（不影响回答）: {}", e.getMessage());
            return null;
        }
    }

    /** 从组合输入中提取【知识库检索候选景点】后的候选 JSON 数组原文 */
    public static String extractCandidatesJson(String composed) {
        if (composed == null || composed.isBlank()) {
            return null;
        }
        int marker = composed.indexOf(Markers.ATTRACTION_CANDIDATES);
        if (marker < 0) {
            // CV-F8（op1，#92）：无候选段标记 → 不从整段 composed（含用户文本）提取
            // （防用户文本中偶合 JSON 数组形态被误认候选=链接注入面）
            return null;
        }
        String segment = composed.substring(marker);
        return extractObjectArrayJson(segment);
    }

    /**
     * AR-2（W 审计修复）：候选数组提取——定位 "[{" 后做引号感知的括号配平扫描。
     *
     * <p> RK（v2.0.7.7）起 composed 候选段之前携带【数据来源说明】/【知识使用规则】
     * 守护文本（内嵌 "[1][3]" 字面量）——旧 {@code extractJsonArray} 取首个 '[' 为
     * 起点解析必败 → 候选恒空 → grounding 观测（M8-2）与 strict-attraction 标注
     * （S-D1）自 v2.0.7.7 起静默失效（DB 实证：grounding_rate 2026-09-19 09:03 后
     * 零非空）。本方法不受前置文本方括号干扰；空数组/无数组返回 null（保持原跳过语义）。</p>
     */
    private static String extractObjectArrayJson(String segment) {
        int start = segment.indexOf("[{");
        if (start < 0) {
            return null;
        }
        boolean inString = false;
        boolean escaped = false;
        int depth = 0;
        for (int i = start; i < segment.length(); i++) {
            char c = segment.charAt(i);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (c == '\\') {
                escaped = true;
                continue;
            }
            if (c == '"') {
                inString = !inString;
                continue;
            }
            if (inString) {
                continue;
            }
            if (c == '[') {
                depth++;
            } else if (c == ']') {
                depth--;
                if (depth == 0) {
                    return segment.substring(start, i + 1);
                }
            }
        }
        return null;
    }

    /** 从会话知识切片（type=itinerary_day 的 content）提取原行程景点名（CK-C5：checker 参数穿透=G-28 注入面）。 */
    public static Set<String> extractPreviousAttractionNames(
            GroundingChecker checker, List<Map<String, Object>> sessionHits) {
        if (checker == null || sessionHits == null || sessionHits.isEmpty()) {
            return Set.of();
        }
        Set<String> names = new LinkedHashSet<>();
        for (Map<String, Object> hit : sessionHits) {
            if (!"itinerary_day".equals(String.valueOf(hit.getOrDefault("type", "")))) {
                continue;
            }
            Object content = hit.get("content");
            if (content != null) {
                names.addAll(com.travel.domain.guard.AttractionGroundingChecker.extractNamesFromText(
                        String.valueOf(content),
                        checker.skipPrefixes())); // CK-C5：裸构造改注入实例面（G-28）
            }
        }
        return names;
    }

    /** 从组合输入中提取候选景点名（【知识库检索候选景点】标记后的 JSON 数组）；
     * CR-A4 放宽 public——AttractionLinkAnnotator 接线复用单源（防解析逻辑分叉），提取失败=空集 */
    public static Set<String> extractCandidateNames(String composed) {
        String json = extractCandidatesJson(composed);
        if (json == null) {
            return Set.of();
        }
        try {
            List<?> list = JsonOps.fromJson(json, List.class);
            if (list == null) {
                return Set.of();
            }
            Set<String> names = new LinkedHashSet<>();
            for (Object o : list) {
                if (o instanceof Map<?, ?> m && m.get("name") != null) {
                    names.add(String.valueOf(m.get("name")).trim());
                }
            }
            return names;
        } catch (Exception e) {
            return Set.of();
        }
    }

    /** 提取最终回答中的指定章节（【xxx】之后到下一个章节标记之前） */
    private static String extractSection(String text, String title) {
        if (text == null) {
            return null;
        }
        String marker = "【" + title + "】";
        int start = text.indexOf(marker);
        if (start < 0) {
            return null;
        }
        int contentStart = start + marker.length();
        int nextSection = text.indexOf("【", contentStart);
        return nextSection > contentStart
                ? text.substring(contentStart, nextSection).trim()
                : text.substring(contentStart).trim();
    }
}
