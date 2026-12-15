package com.travel.domain.pipeline;

import com.travel.common.config.ChatIntent;
import lombok.extern.slf4j.Slf4j;
import com.travel.common.trace.SpanCollector;
import com.travel.memory.facade.MemoryFacade;
import org.springframework.beans.factory.annotation.Autowired;
import com.travel.domain.memory.KnowledgeRetrievalService;
import com.travel.domain.memory.RagInjectionProperties;
import com.travel.domain.memory.SessionKnowledgeWriter;
import com.travel.domain.memory.shortterm.ContextComposer;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.regex.Pattern;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * M3-16：MessagePipeline 步骤 7「预算」。
 * 检索注入（候选/会话知识/共识）+ 上下文组装与四档预算兜底从 ChatService 抽出为独立可测步骤。
 *
 * <p>M4-5 增量（均在 compose 内做前置处理，BudgetContext 契约不变）：</p>
 * <ul>
 *   <li>M4-5a 在线相关性 Judge：enabled 且 PLANNING/REFINE 意图时用轻模型判定两段注入相关性，
 *       不相关段置空；RECALL/PROFILE/CHAT/FUNCTIONAL 豁免（回顾类必用会话知识）；默认关；</li>
 *   <li>M4-5b 会话知识二次取父：itinerary_day 命中按 seq 前缀取回该行程全部天块替换命中子块，
 *       解决 topK 截断丢天问题；RECALL 骨架与【会话知识参考】同源受益，无需改路由；默认开、
 *       取父失败降级保留原命中。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChatBudgetStep implements ChatPipelineStep {

    /** B3.2：步骤顺序——步骤 7「预算」（依据 R7-pipeline-mapping 现发送链步骤序 7，ChatService :534）。 */
    static final int STEP_ORDER = 7;

    @Override
    public int order() {
        return STEP_ORDER;
    }

    /** S-B6a：Span 采集挂点（Z-4e：构造注入统一——SpanCollector 为 @Component bean，注入语义与 optional setter 等价） */
    private final SpanCollector spanCollector;

    /**
     * 组装结果：注入文本、token 数、画像/历史段（可能被预算兜底收紧）、候选与会话命中
     * （会话命中供步骤 8 路由 RECALL 消费）。
     */
    public record BudgetContext(String composed, int inputTokens,
                                String profileContext, String historySection,
                                String candidates, List<Map<String, Object>> sessionHits) {
    }

    private final KnowledgeRetrievalService knowledgeRetrievalService;
    private final SessionKnowledgeWriter sessionKnowledgeWriter;
    private final ContextComposer contextComposer;
    private final RagInjectionProperties ragInjectionProperties;
    private final RagJudge ragJudge;
    private final RagJudgeProperties ragJudgeProperties;
    private final MemoryFacade memoryFacade;
    /** BW-1/CA-2a：注入正则集唯一提供者（词汇源/缓存/ROLE_TOKENS=框架 PatternProvider 单源，壳已退役） */
    private final com.agentic.framework.core.content.PatternProvider injectionPatternProvider;

    /** CB-2a：统一消毒 Port（可选注入=MemorySanitizerWiring @Bean；Port 在=含毒性 block
     * 的同源词表消毒（E-127 披露正面增强=毒性词组装面新增剥离）；Port 缺省=旧注入面回退，
     * 既有直构测试逐字节等价）。 */
    @Autowired(required = false)
    com.agentic.framework.core.content.ContentSanitizerPort contentSanitizerPort;

    /** CN-D1b：precise-constraint 解析器（可选注入=lightModel+模板依赖；缺省=约束面
     * 直通无参检索=旧行为）。 */
    @Autowired(required = false)
    com.travel.domain.constraint.PreciseConstraintParser preciseConstraintParser;

    // CN-D11：字段子闸四键（缺省 false=休眠；开闸=审计段逐键——SOP 见
    // docs/zcode/20261110_cn/structquery_gate_sop.md；过滤点=D1b 解析后传参前，02 复审）
    @Value("${travel.precise-constraint.fields.rating-min.enabled:false}")
    private boolean fieldRatingMinEnabled;
    @Value("${travel.precise-constraint.fields.ticket-price-max.enabled:false}")
    private boolean fieldTicketPriceMaxEnabled;
    @Value("${travel.precise-constraint.fields.free-only.enabled:false}")
    private boolean fieldFreeOnlyEnabled;
    @Value("${travel.precise-constraint.fields.open-hours.enabled:false}")
    private boolean fieldOpenHoursEnabled;

    // CP-C1：分城子闸两键（新增键白名单恰两面）——逗号标量（E-168 第 5 例判例：流列表
    // @Value 聚合绑定恒落默认，禁 List<String>）；缺省 ""=全域=现行为字节等价；
    // 开闸=enabled true+cities 探针集（SOP docs/zcode/20261110_cn/structquery_gate_sop.md）
    @Value("${travel.precise-constraint.fields.rating-min.cities:}")
    private String fieldRatingMinCities;
    @Value("${travel.precise-constraint.fields.open-hours.cities:}")
    private String fieldOpenHoursCities;

    /** CN-D11：字段子闸过滤+trace dropped-fields（同点实现=02 复审修正；freeOnly
     * 无传输落点面同 gate）。 */
    /** CP-C1：分城子闸判定——cities 空/全空白→true（全域=字节等价缺省）；否则 ChatWordLists
     *  别名∪清单城并集最长匹配（ChatRoutingStep CN-G2b 三面同款）命中 cities 白名单→true，
     *  未命中/无城/词表缺失→false（保守收紧；city-not-allowed 由调用点 dropped 日志承载）。 */
    private boolean cityAllows(String cities, String message) {
        if (cities == null || cities.isBlank()) {
            return true;
        }
        java.util.Set<String> allowSet = new java.util.HashSet<>();
        for (String c : cities.split(",")) {
            if (!c.isBlank()) {
                allowSet.add(c.trim());
            }
        }
        if (allowSet.isEmpty()) {
            return true;
        }
        if (message == null || wordLists == null) {
            return false;
        }
        // CX-F7b：匹配段=单原语（键集不变；归一/blocklist 新增面登记）
        String matched = com.travel.common.util.CityNames.resolveCity(
                message, wordLists.cityAliasMap(),
                wordLists.getFact().getCities(), com.travel.common.util.CityNames.blocklist());
        return matched != null && allowSet.contains(matched);
    }

    private com.travel.domain.constraint.ConstraintSpec applyFieldGates(
            com.travel.domain.constraint.ConstraintSpec spec, String message) {
        if (spec == null) {
            return null;
        }
        java.util.List<String> dropped = new java.util.ArrayList<>();
        // CP-C1：分城子闸——ratingMin/openHours 两面在 cityAllows 未过时一并 dropped
        //（cities 缺省 ""=cityAllows 恒 true=改前判据逐字节等价）
        boolean ratingMinAllowed = fieldRatingMinEnabled && cityAllows(fieldRatingMinCities, message);
        boolean openHoursAllowed = fieldOpenHoursEnabled && cityAllows(fieldOpenHoursCities, message);
        if (!ratingMinAllowed && spec.ratingMin() != null) {
            dropped.add("ratingMin");
        }
        if (!fieldTicketPriceMaxEnabled && spec.ticketPriceMax() != null) {
            dropped.add("ticketPriceMax");
        }
        if (!fieldFreeOnlyEnabled && spec.freeOnly() != null) {
            dropped.add("freeOnly");
        }
        boolean openHoursDropped = (!openHoursAllowed)
                && (spec.openHoursAfter() != null || spec.openHoursBefore() != null);
        if (openHoursDropped) {
            dropped.add("openHours");
        }
        if (dropped.isEmpty()) {
            return spec;
        }
        log.info("[ChatBudget] 字段子闸 dropped-fields={}: sessionId 面约束域收紧（开闸 SOP 逐键；"
                + "CP-C1 分城面：城市未过探针集时 ratingMin/openHours 附带 city-not-allowed）",
                dropped);
        return new com.travel.domain.constraint.ConstraintSpec(
                fieldTicketPriceMaxEnabled ? spec.ticketPriceMax() : null,
                ratingMinAllowed ? spec.ratingMin() : null,
                fieldFreeOnlyEnabled ? spec.freeOnly() : null,
                openHoursAllowed ? spec.openHoursAfter() : null,
                openHoursAllowed ? spec.openHoursBefore() : null,
                spec.topN(), spec.sortBy());
    }

    /** CP-C1：测试可见面（包级=同包直构测试；生产零消费）。 */
    com.travel.domain.constraint.ConstraintSpec applyFieldGatesForTest(
            com.travel.domain.constraint.ConstraintSpec spec, String message) {
        return applyFieldGates(spec, message);
    }

    /** MR-C3：语义召回注入 top-K（{@code travel.memory.recall-semantic-top-k}，默认 0=关闭，E-33） */
    @Value("${travel.memory.recall-semantic-top-k:0}")
    private int recallSemanticTopK;

    /** CK-A3（G-13）：直答检索放行键（04 键目录 A3 两行；committed true，回退 false=旧行为字节等价；
     *  与 A1 硬路由两闸独立——关此键不影响意图面）。 */
    @Value("${travel.chat.direct-answer.retrieval.enabled:true}")
    private boolean directAnswerRetrievalEnabled;

    /** CK-A3：FUNCTIONAL 检索深度（独立于规划面 attraction-candidates-top-k，互不影响）。 */
    @Value("${travel.chat.direct-answer.retrieval.top-k:3}")
    private int directAnswerRetrievalTopK;

    /** 配置面（单测注入用；生产由 @Value 绑定） */
    void setRecallSemanticTopK(int recallSemanticTopK) {
        this.recallSemanticTopK = recallSemanticTopK;
    }

    void setDirectAnswerRetrievalEnabled(boolean v) {
        this.directAnswerRetrievalEnabled = v;
    }

    void setDirectAnswerRetrievalTopK(int v) {
        this.directAnswerRetrievalTopK = v;
    }

    /**
     * CU-2（遗留 #42）：budget span 增记「本轮实际提供给模型的候选 docId」。
     *
     * <p>忠实度评测的判官上下文必须取被测链路的真实上下文：检索含 LLM 扩展（HyDE/查询扩展），
     * 逐次结果不稳定，事后按原始问句重检索（即使同 topK）不等于本轮当时所见；判官若用独立检索
     * 当事实依据，会把库内真实候选误判为「编造」。仅观测属性、零行为影响；
     * 缺省 false=span 属性逐字节等价。</p>
     */
    @Value("${travel.trace.candidate-doc-ids-enabled:false}")
    private boolean candidateDocIdsEnabled;

    /** 配置面（单测注入用；生产由 @Value 绑定） */
    void setCandidateDocIdsEnabled(boolean v) {
        this.candidateDocIdsEnabled = v;
    }

    /** CK-A3：A1 定位词表复用（可选注入=@ConditionalOnResource 装配面；缺省=旧行为不放行）。 */
    @Autowired(required = false)
    com.travel.common.config.ChatWordLists wordLists;

    /** CY-A5c（审计裁决 CY-AUDIT-5）：本轮城市优先（与 ChatRoutingStep 同键同缺省；@Value 字段带初始化值）。 */
    @org.springframework.beans.factory.annotation.Value("${travel.chat.attraction-search.turn-city-priority-enabled:true}")
    private boolean turnCityPriorityEnabled = true;

    /** 包级=单测直设面 */
    void setTurnCityPriorityEnabled(boolean v) {
        this.turnCityPriorityEnabled = v;
    }

    // ============ BT-7b（L2 组装时防御）：compose 出口单点消毒 ============
    // 词表单源=application-chat.yml travel.guard.prompt-injection.*（与 PromptInjectionRule/L3
    // 用户输入门同源，block+warn 全量）；角色伪装 4 token 代码级固化（与 BT-7a 同表）。
    // ㊿⁺ never ADD：消毒只移除危险内容（危险短语删匹配段、控制字符丢弃），禁围栏/禁分隔符/
    // 禁改 composed 格式；整体收缩超 10% 记 warn（预算 token 取消毒前值=只会高估，安全方向）。
    // BW-1：词汇源/缓存/消毒本体迁 guard.InjectionPatternProvider+common.PromptSanitizers 单源，
    // 本类保留包私有薄委托（签名不变=既有测试锚零断裂），行为逐字节不变（金样对拍）。

    // CV-G4a：ROLE_TOKENS 硬编码退役（框架面只读 role-line-prefixes 既有键，缺失 fail-fast）

    /** 词表编译（包私有=单测执法；薄委托 PromptSanitizers 单源） */
    static List<Pattern> buildPatterns(List<String> keywords) {
        return com.agentic.framework.core.content.PromptSanitizers.buildPatterns(keywords);
    }

    private List<Pattern> injectionPatterns() {
        return injectionPatternProvider.injectionPatterns();
    }

    /** 消毒本体（包私有=单测执法；薄委托 PromptSanitizers.sanitize，算法逐行搬迁零改写）。 */
    static String sanitizeComposed(String composed, List<Pattern> patterns) {
        return com.agentic.framework.core.content.PromptSanitizers.sanitize(composed, patterns);
    }

    /**
     * 组装 画像+历史+共识+会话知识+候选+当前问题，并执行四档 token 预算兜底
     * （F63/F66 预检索门控、F78 C3 会话知识检索、F83 topK、F85 共识、M3-9 兜底、M4-5a/b 前置处理）。
     */
    public BudgetContext compose(String sessionId, Long userId, ChatIntent intent,
                                 String message, String profileContext, String historySection) {
        return compose(sessionId, userId, intent, message, profileContext, historySection,
                "", java.util.List.of());
    }

    /** M23（E1）：八参重载——anchorSection 由 ChatService 渲染传入；anchorIds 过滤行程切片。 */
    public BudgetContext compose(String sessionId, Long userId, ChatIntent intent,
                                 String message, String profileContext, String historySection,
                                 String anchorSection, java.util.List<Long> anchorIds) {
        return compose(sessionId, userId, intent, message, profileContext, historySection,
                anchorSection, anchorIds, "", "");
    }

    /** M23b（E4）：十参重载——preferenceSection 注入 + querySuffix 检索拼接。 */
    public BudgetContext compose(String sessionId, Long userId, ChatIntent intent,
                                 String message, String profileContext, String historySection,
                                 String anchorSection, java.util.List<Long> anchorIds,
                                 String preferenceSection, String preferenceQuerySuffix) {
        // S-B6a：预算/注入段 span（requestId 取自既有 TraceContext 同线程上下文——不新增 ThreadLocal）
        String rid = com.agentic.framework.trace.core.TraceContext.active()
                ? com.agentic.framework.trace.core.TraceContext.current().requestId : null;
        SpanCollector.Span span = rid == null ? null : spanCollector.startSpan(rid, "budget", "pipeline");
        try {
            BudgetContext ctx = composeInternal(sessionId, userId, intent, message, profileContext,
                    historySection, anchorSection, anchorIds, preferenceSection, preferenceQuerySuffix);
            if (span != null) {
                Map<String, Object> attrs = new LinkedHashMap<>();
                attrs.put("intent", String.valueOf(intent));
                attrs.put("inputTokens", ctx.inputTokens());
                attrs.put("composedChars", ctx.composed() == null ? 0 : ctx.composed().length());
                if (candidateDocIdsEnabled) {
                    // CU-2（遗留 #42）/ CW-J2：终态候选 docId ∪ 工具检索 docId（保持注入段顺序在前、去重追加）
                    List<String> injected = extractCandidateDocIds(ctx.candidates());
                    List<String> toolDocIds = toolDocIdLedger == null ? List.of() : toolDocIdLedger.drain(rid);
                    java.util.LinkedHashSet<String> merged = new java.util.LinkedHashSet<>(injected);
                    merged.addAll(toolDocIds);
                    List<String> candidateDocIds = List.copyOf(merged);
                    attrs.put("candidateDocIds", candidateDocIds);
                    attrs.put("candidateCount", candidateDocIds.size());
                    attrs.put("toolDocIdCount", toolDocIds.size());
                    // CY-D6 op b：候选/工具检索计数观测属性
                    if (com.agentic.framework.trace.core.TraceContext.active()) {
                        com.agentic.framework.trace.core.TraceContext.current()
                                .attribute("candidates.count", String.valueOf(candidateDocIds.size()));
                        com.agentic.framework.trace.core.TraceContext.current()
                                .attribute("tools.docids", String.valueOf(toolDocIds.size()));
                    }
                }
                spanCollector.endSpan(rid, span, "ok", attrs);
            }
            return ctx;
        } catch (RuntimeException e) {
            if (span != null) {
                spanCollector.endSpan(rid, span, "error", Map.of("intent", String.valueOf(intent)));
            }
            throw e;
        }
    }

    /** CW-J2：按 requestId 键控的工具检索 docId 台账（optional=直构测试 null 安全跳过）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.travel.domain.agent.support.ToolDocIdLedger toolDocIdLedger;

    /**
     * CU-2（遗留 #42）：从最终注入的候选载体提取 docId 序（保持注入序）。
     *
     * <p>载体形态不是纯 JSON：{@code 说明文本 + "\n" + JSON 数组}，其后还可能拼接联网补全/冲突提示
     * （KnowledgeRetrievalServiceImpl 返回值）；说明文本内含行内方括号（如来源编号 {@code [1][3]}），
     * 故数组必定位「行首的 '['」而非首个 '['。非 JSON（拒答指引文案）→ 空表；
     * 解析异常 fail-open 空表（观测属性不得阻断主链）。</p>
     */
    static List<String> extractCandidateDocIds(String candidates) {
        if (candidates == null || candidates.isBlank()) {
            return List.of();
        }
        List<Map> items = parseCandidateArray(candidates);
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        List<String> ids = new ArrayList<>();
        for (Map item : items) {
            if (item == null) {
                continue;
            }
            Object id = item.get("docId") != null ? item.get("docId") : item.get("id");
            if (id != null && !String.valueOf(id).isBlank()) {
                ids.add(String.valueOf(id));
            }
        }
        return List.copyOf(ids);
    }

    /** 定位并解析候选 JSON 数组：优先行首 '['（Jackson 不校验尾随 token=其后提示文本可容忍），
     *  逐个候选起始位试解析；均败再按整串纯数组兜底；仍败返回空表。 */
    private static List<Map> parseCandidateArray(String text) {
        int nl = -1;
        while (true) {
            nl = text.indexOf("\n[", nl + 1);
            if (nl < 0) {
                break;
            }
            List<Map> parsed = tryParseArray(text.substring(nl + 1));
            if (parsed != null && !parsed.isEmpty()) {
                return parsed;
            }
        }
        List<Map> whole = tryParseArray(text.trim());
        return whole != null ? whole : List.of();
    }

    @SuppressWarnings("unchecked")
    private static List<Map> tryParseArray(String json) {
        try {
            return (List<Map>) com.travel.common.util.JsonUtils.parseList(json, Map.class);
        } catch (Exception e) {
            return null;
        }
    }

    /** S-B6a：原 compose 本体（包内可见提取，便于挂 span） */
    BudgetContext composeInternal(String sessionId, Long userId, ChatIntent intent,
                                  String message, String profileContext, String historySection,
                                  String anchorSection, java.util.List<Long> anchorIds,
                                  String preferenceSection, String preferenceQuerySuffix) {
        // F63：确定性预检索注入——把知识库候选景点放入上下文，确保聊天链消费知识库。
        // F66：非检索意图（画像/偏好/闲聊类）跳过预检索，避免无关候选污染上下文。
        // M4-2：topK 配置化（travel.rag.*，默认值等于 F63/F83 硬编码）
        // AD-4a：知识库检索与会话检索并行（两调用输入独立：query=message+suffix、
        // sessionId+message——互不依赖；CompletableFuture.allOf 汇合）。
        // 异常语义保持：join 的 CompletionException 解包重抛原异常（额度 40303/熔断
        // 上抛类型不得被包装改变）；意图门控语义不变（非检索意图不发起知识库调用，
        // 会话检索本就无条件执行）。
        boolean needRetrieval = needsKnowledgeRetrievalByIntent(intent);
        // CN-D1b：约束解析前置（PRECISE_CONSTRAINT 面）——parse 内建 3s 超时；失败降级
        // 无参检索+WARN（02 逐字）。spec.present() 才走约束检索（retrieveCandidatesWithConstraints
        // 内部再分流；CO-D1：freeOnly 传输落点已接通=Port 第十参透传 spec.freeOnly——
        // supersede 原"无传输落点=QU 面承接"过渡裁定，javadoc 见 KnowledgeRetrievalService）。
        final com.travel.domain.constraint.ConstraintSpec constraintSpec;
        if (intent == ChatIntent.PRECISE_CONSTRAINT && needRetrieval && preciseConstraintParser != null) {
            com.travel.domain.constraint.ConstraintSpec parsed = null;
            try {
                parsed = preciseConstraintParser.parse(message);
            } catch (Exception e) {
                log.warn("[ChatBudget] 约束解析失败，降级无参检索: sessionId={}, error={}",
                        sessionId, e.getMessage());
            }
            var preGateSpec = parsed != null && parsed.present() ? parsed : null;
            // CN-D11：字段子闸过滤（解析后传参前=02 复审修正；trace dropped-fields 同点）
            constraintSpec = preGateSpec == null ? null : applyFieldGates(preGateSpec, message);
        } else {
            constraintSpec = null;
        }
        // CK-A3（G-13 幻觉断链修复）：直答检索放行——FUNCTIONAL+定位词（A1 词表复用）经既有
        // 「候选」段通道进组合输入（DirectRouteHandler 直答消费 ctx.composed()=候选随组合文本
        // 接地；与 PLANNING 同一通道=结构一致；候选处于 com.agentic.framework.core.content.UserFence.wrap 包裹内=间接注入安全面，
        // 设计披露并采纳）。top-k 独立键=规划面 attraction-candidates-top-k 不受影响。
        boolean directAnswerRetrieval = directAnswerRetrievalEligible(intent, message);
        if (directAnswerRetrieval) {
            needRetrieval = true;
        }
        // CA-3c：裸 supplyAsync 收敛 LlmCallRunner 无超时重载（R14-1——禁 orTimeout(0)；
        // commonPool 显式传递=执行器语义等价，命名观测+异常统一日志）
        // CO-E6：异步段 trace 搬运（捕获/回放——观测面修复，S-4；lambda 提局部变量=嵌套三元解析歧义规避）
        // CY-A5c（审计裁决 CY-AUDIT-5）：城市级候选需要目的地，而目的地上下文此前只在路由步骤（步骤 8）设置，
        // 且本检索在 budget-parallel 线程上执行——这里按与路由“本轮城”同一原语解析城市，并带到工作线程上。
        // 开关关/本轮无城市=null=旧行为。
        final String candidateCity = intent == ChatIntent.PLANNING
                ? turnCityForCandidates(preferenceSection, message) : null;
        final String candidateQuery = message + (preferenceQuerySuffix == null ? "" : preferenceQuerySuffix);
        final int candidateTopK = directAnswerRetrieval ? directAnswerRetrievalTopK
                : ragInjectionProperties.getAttractionCandidatesTopK();
        java.util.function.Supplier<String> candidatesTask = com.agentic.framework.trace.core.TraceContext
                .propagate(() -> constraintSpec != null
                        ? knowledgeRetrievalService.retrieveCandidatesWithConstraints(candidateQuery, candidateTopK, constraintSpec)
                        : retrieveCandidatesWithCity(candidateCity, candidateQuery, candidateTopK, intent == ChatIntent.PLANNING));
        // CX-H6（D11）：并行取数改走命名执行器（公共池不可观测、不受纳管、无关任务互相挤占）
        java.util.concurrent.CompletableFuture<String> candidatesFuture = needRetrieval
                ? com.agentic.framework.core.exec.LlmCallRunner.supplyAsync("chat-budget-candidates",
                        com.agentic.framework.core.exec.AgenticExecutors.sharedVirtual("budget-parallel"), candidatesTask)
                : java.util.concurrent.CompletableFuture.completedFuture("[]");
        java.util.concurrent.CompletableFuture<List<Map<String, Object>>> sessionHitsFuture =
                com.agentic.framework.core.exec.LlmCallRunner.supplyAsync("chat-budget-session-hits",
                        com.agentic.framework.core.exec.AgenticExecutors.sharedVirtual("budget-parallel"),
                        com.agentic.framework.trace.core.TraceContext.propagate(
                        () -> sessionKnowledgeWriter.searchStructured(
                        sessionId, message, ragInjectionProperties.getSessionContextTopK())));
        String candidates;
        List<Map<String, Object>> sessionHits;
        try {
            java.util.concurrent.CompletableFuture.allOf(candidatesFuture, sessionHitsFuture).join();
            candidates = candidatesFuture.join();
            sessionHits = sessionHitsFuture.join();
        } catch (java.util.concurrent.CompletionException ce) {
            Throwable cause = ce.getCause() == null ? ce : ce.getCause();
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            throw ce;
        }
        // Phase C/F78（C3）：按需检索本会话历史知识（结构化，供共识层与注入共用，只检索一次）
        // F83：topK 放大（默认 8），避免类型加分把行程切片挤出注入（E4 召回问题）
        // MR-C3：语义召回注入——按前缀附加召回近会话蒸馏产物（type∈{semantic,entity}，seq 前缀
        // distill:，与 C2 落库口径同源）。K=travel.memory.recall-semantic-top-k，默认 0=关闭：
        // 零额外调用、sessionHits 原样（逐字节等价，E-33）；按 seq 去重、上限 K 条。
        if (recallSemanticTopK > 0) {
            List<Map<String, Object>> distilled = sessionKnowledgeWriter.fetchBySeqPrefix(sessionId, "distill:");
            if (distilled != null && !distilled.isEmpty()) {
                Set<String> seenSeqs = new HashSet<>();
                for (Map<String, Object> h : sessionHits) {
                    seenSeqs.add(String.valueOf(h.get("seq")));
                }
                List<Map<String, Object>> merged = new ArrayList<>(sessionHits);
                for (Map<String, Object> h : distilled) {
                    if (merged.size() >= sessionHits.size() + recallSemanticTopK) {
                        break;
                    }
                    Object type = h.get("type");
                    if (("semantic".equals(type) || "entity".equals(type))
                            && seenSeqs.add(String.valueOf(h.get("seq")))) {
                        merged.add(h);
                    }
                }
                sessionHits = merged;
            }
        }
        // M23（E2）：锚定非空时，itinerary_day 切片只保留锚定集合内的行程——
        // 注意力切换的结构保证（AI 不再沿用切换前的旧规划）
        if (anchorIds != null && !anchorIds.isEmpty()) {
            sessionHits = sessionHits.stream()
                    .filter(h -> {
                        Object seq = h.get("seq");
                        if (seq == null || !seq.toString().startsWith("itin:")) {
                            return true; // 非行程切片不受过滤
                        }
                        return anchorIds.stream().anyMatch(id -> seq.toString().startsWith("itin:" + id + ":"));
                    })
                    .toList();
        }
        // M4-5b：二次取父——itinerary_day 命中被 topK 截断丢天时，按 seq 前缀补全该行程全部天块
        sessionHits = expandItineraryParentView(sessionId, sessionHits);
        String sessionContext = SessionKnowledgeWriter.format(sessionHits);
        // F85：会话事实共识——同主题 feedback 覆盖旧 constraint，注入【会话最新确认】
        String consensus = memoryFacade.renderFacts(memoryFacade.consolidateFacts(sessionHits));
        // M4-5a：在线相关性 Judge——不相关段置空（fail-open，见 RagJudge）
        if (judgeApplicable(intent, sessionContext, candidates)) {
            RagJudge.JudgeResult verdict = ragJudge.judge(message, sessionContext, candidates);
            boolean stripSession = !verdict.sessionKnowledgeRelevant();
            boolean stripCandidates = !verdict.attractionCandidatesRelevant();
            if (stripSession) {
                sessionContext = "";
            }
            if (stripCandidates) {
                candidates = "[]";
            }
            // CY-D6 op b：RagJudge 剥离面观测（session/candidates/both/none）
            if (com.agentic.framework.trace.core.TraceContext.active()) {
                com.agentic.framework.trace.core.TraceContext.current().attribute("judge.stripped",
                        stripSession && stripCandidates ? "both"
                                : stripSession ? "session" : stripCandidates ? "candidates" : "none");
            }
        }
        // AF 审计 AR-4 终点守卫（2026-09-28 实弹命中幻觉链闭环）：PLANNING/REFINE 下候选终态为
        // 空（检索空/RagJudge 剥离/hard-filter 全滤）时注入拒答指引——ContextComposer:191 对 "[]"
        // 省略整段，监督者收不到任何知识段即按模板编造景点（实测"中科院物理研究所 评分4.7"）；
        // 服务层 abstain 文本（KnowledgeRetrievalServiceImpl 空分支/all-low 分支）也会被 Judge
        // 剥回 "[]"，故守卫必须位于 judge 之后、compose 之前。RECALL 豁免（回顾类依赖会话知识
        // 而非景点候选，注入拒答会误伤合法回顾回答）。回滚=删除本 if 块。
        if ((intent == ChatIntent.PLANNING || intent == ChatIntent.REFINE)
                && (candidates == null || candidates.isBlank() || "[]".equals(candidates.trim()))) {
            candidates = com.travel.common.util.PromptFiles.get("rag_abstain_note");
        }
        // M3-9：上下文组装与四档预算兜底收敛到 ContextComposer（行为等价）
        ContextComposer.ComposedContext cc = contextComposer.compose(sessionId, userId,
                profileContext, historySection, consensus, sessionContext, candidates, message,
                anchorSection);
        // BT-7b（L2）：组装出口单点消毒——CB-2a 起统一消毒 Port（Port 在=含毒性 block 的
        // 同源词表，E-127 披露：毒性词在组装面额外剥除；Port 缺省=旧注入面回退逐字节等价）；
        // 全消费方共此单点；只移除（never ADD）；token 取消毒前值=预算只高估不低估（安全方向）；
        // 收缩超 10% 记 warn 供审计窗核查词表误伤。
        String composedText = contentSanitizerPort != null
                ? contentSanitizerPort.sanitize(cc.text())
                : sanitizeComposed(cc.text(), injectionPatterns());
        if (composedText != null && cc.text() != null
                && composedText.length() * 10 < cc.text().length() * 9) {
            log.warn("[ChatBudgetStep] 消毒长度变化超 10%: before={}, after={} (sessionId={})",
                    cc.text().length(), composedText.length(), sessionId);
        }
        return new BudgetContext(composedText, cc.tokens(), cc.profileContext(), cc.historySection(),
                candidates, sessionHits);
    }

    /**
     * F85：意图驱动的知识预检索门控（取代 F66 独立关键词表，避免两套启发式漂移）。
     * PROFILE/CHAT/FUNCTIONAL → 跳过预检索；PLANNING/REFINE/RECALL → 开启。
     * CY-A7：思考链发射面复用同一判定。
     */
    public static boolean needsKnowledgeRetrievalByIntent(ChatIntent intent) {
        // CM-F3：PRECISE_CONSTRAINT 纳入 planning 族（总闸 true 时分类器才产该意图=gate-off
        // 零行为；同链预检索/拒答兜底/RagJudge 承载）
        return intent == ChatIntent.PLANNING || intent == ChatIntent.REFINE || intent == ChatIntent.RECALL
                || intent == ChatIntent.PRECISE_CONSTRAINT;
    }

    /** CY-A5c：本轮城市（与 ChatRoutingStep 本轮城同一解析原语；开关关/词表缺位=null）。 */
    private String turnCityForCandidates(String preferenceSection, String message) {
        if (!turnCityPriorityEnabled || wordLists == null || message == null) {
            return null;
        }
        String input = (preferenceSection == null || preferenceSection.isBlank() ? "" : preferenceSection + "\n") + message;
        return com.travel.common.util.CityNames.resolveCity(
                input, wordLists.cityAliasMap(),
                wordLists.getFact().getCities(), com.travel.common.util.CityNames.blocklist());
    }

    /** CY-A5c：带着本轮城市执行候选检索——工作线程自己设置、自己读取、自己清空（不跨线程传 ThreadLocal）。 */
    private String retrieveCandidatesWithCity(String candidateCity, String query, int topK, boolean exploratory) {
        return com.travel.domain.agent.support.DestinationContext.runWith(candidateCity, () -> {
            return knowledgeRetrievalService.retrieveCandidates(query, topK, exploratory);
        });
    }

    /**
     * CK-A3（G-13）：直答检索放行门控——enabled 键 + intent=FUNCTIONAL + 消息命中 A1
     * name-query 词表（硬路由词复用：硬路由 FUNCTIONAL 已保证无 guard 词；五类词命中的
     * FUNCTIONAL 如"你能做什么"不命中定位词=不放行）。wordLists 缺省
     * （@ConditionalOnResource 装配面缺失）=不放行（旧行为字节等价）。
     */
    private boolean directAnswerRetrievalEligible(ChatIntent intent, String message) {
        if (!directAnswerRetrievalEnabled || intent != ChatIntent.FUNCTIONAL || wordLists == null) {
            return false;
        }
        java.util.List<String> nq = hardRouteWords("name-query"); // CM-B1a：hard-routes 单源（E-169 旧键删净）
        return nq != null && !nq.isEmpty() && com.travel.common.util.AgentOutputUtils.containsAny(
                message == null ? "" : message.trim(), nq.toArray(new String[0]));
    }

    /** CM-B1a：hard-routes[name=routeName] 词面取数（E-169：旧键 heuristics.name-query 已删；
     *  缺路由=空表=不放行=旧行为字节等价）。 */
    private java.util.List<String> hardRouteWords(String routeName) {
        if (wordLists.getHardRoutes() == null) {
            return java.util.List.of();
        }
        return wordLists.getHardRoutes().stream()
                .filter(r -> routeName.equals(r.getName()))
                .findFirst()
                .map(r -> r.getWords() == null ? java.util.List.<String>of() : r.getWords())
                .orElse(java.util.List.of());
    }

    /**
     * M4-5a：Judge 适用条件——开关开启 + 意图 ∈ {PLANNING, REFINE}
     * （RECALL/PROFILE/CHAT/FUNCTIONAL 豁免：回顾类必须消费会话知识）+ 至少一段非空。
     * CA-1c：candidates 空串/空白不再判真（空串=无检索面不应开 Judge；旧判断仅排除
     * "[]" 字面量，"" 从第二条件漏过开 Judge 空转）。
     */
    private boolean judgeApplicable(ChatIntent intent, String sessionContext, String candidates) {
        if (!ragJudgeProperties.isEnabled()) {
            return false;
        }
        if (intent != ChatIntent.PLANNING && intent != ChatIntent.REFINE) {
            return false;
        }
        // CB-3d：字面量 "[]" 判定补 trim（空白填充形态漏过=Judge 空转 LLM 调用浪费）
        return !sessionContext.isBlank() || (!candidates.isBlank() && !"[]".equals(candidates.trim()));
    }

    /**
     * M4-5b：会话知识二次取父（by-prefix）。
     *
     * <p>解析 itinerary_day 命中的 seq 提取行程 id（去重，通常 1 个）→ 每个行程 id 调一次
     * {@link SessionKnowledgeWriter#fetchBySeqPrefix} 取回<b>全部</b>天块，<b>替换</b>原命中子块
     * （其余类型条目原样保留，插入位置为该行程首个命中处，排序稳定）。取回块沿用被替换块的
     * 最小 score，保持与原命中列表的排序稳定性。取父失败/关闭时原样返回（回归零风险）。</p>
     */
    private List<Map<String, Object>> expandItineraryParentView(String sessionId,
                                                                List<Map<String, Object>> hits) {
        if (!ragInjectionProperties.isParentContextEnabled() || hits == null || hits.isEmpty()) {
            return hits;
        }
        // 1. 收集命中的行程 id（去重）与各行程被替换块的最小 score（排序稳定锚点）
        Map<String, Double> minScoreByItin = new LinkedHashMap<>();
        for (Map<String, Object> hit : hits) {
            if (!isItineraryDay(hit)) {
                continue;
            }
            String itinId = SessionKnowledgeWriter.planIdOf(hit);
            if (itinId != null) {
                minScoreByItin.merge(itinId, scoreOf(hit), Math::min);
            }
        }
        if (minScoreByItin.isEmpty()) {
            return hits;
        }
        // 2. 逐命中重建列表：行程命中替换为父视图天块，其余类型原样保留
        List<Map<String, Object>> out = new ArrayList<>(hits.size());
        Set<String> expanded = new HashSet<>();
        Set<String> failed = new HashSet<>();
        for (Map<String, Object> hit : hits) {
            String itinId = isItineraryDay(hit) ? SessionKnowledgeWriter.planIdOf(hit) : null;
            if (itinId == null || !minScoreByItin.containsKey(itinId)) {
                out.add(hit); // 非 itinerary_day / seq 异常：原样保留
                continue;
            }
            if (expanded.contains(itinId)) {
                continue; // 同行程后续命中子块已被父视图覆盖（按 chunkId/id 天然去重）
            }
            if (failed.contains(itinId)) {
                out.add(hit); // 取父已失败的行程：保留原命中子块，不重试
                continue;
            }
            List<Map<String, Object>> parentDays =
                    sessionKnowledgeWriter.fetchBySeqPrefix(sessionId, "itin:" + itinId + ":");
            if (parentDays.isEmpty()) {
                failed.add(itinId);
                out.add(hit); // 取父失败降级：保留原命中子块（同行程后续命中同样保留）
                continue;
            }
            expanded.add(itinId);
            double minScore = minScoreByItin.getOrDefault(itinId, 0.0);
            for (Map<String, Object> day : parentDays) {
                Map<String, Object> m = new LinkedHashMap<>(day);
                m.put("score", minScore); // 沿用被替换块的最小 score，保持排序稳定
                out.add(m);
            }
        }
        return out;
    }

    private static boolean isItineraryDay(Map<String, Object> hit) {
        return "itinerary_day".equals(String.valueOf(hit.getOrDefault("type", "")));
    }

    private static double scoreOf(Map<String, Object> hit) {
        Object v = hit.get("score");
        return v instanceof Number n ? n.doubleValue() : 0.0;
    }

    /** CJ-B4 收编锚（轮二）：管线统一入口——委托六参 compose 基面（原方法保持 public 不降级，
     *  编排器翻 true 后降级=CK），画像/历史段读 ctx.memory 产物（wither 链 Memory(6)→Budget(7)），
     *  BudgetContext 经 withBudget 回写。披露：八参/十参扩展面（anchorSection/anchorIds/
     *  preferenceSection/querySuffix）为 ChatService 高级场景入参，管线基面走空默认——
     *  编排器等价双跑后若需扩展字段经 attributes 承载=CK。 */
    @Override
    public ChatPipelineContext execute(ChatPipelineContext ctx) {
        ChatMemoryStep.MemoryContext mem = ctx.memory();
        // CK-B2a（K-15 Budget 扩展字段清偿）：管线基面读 ctx 四扩展字段调十参面——
        // 编排器路径与 ChatService 高级场景入参同面（锚定段/锚定集合/偏好段/检索后缀）；
        // ctx compact 构造器 null 归一（""/List.of()）=六参基面既有默认逐字节（等价律
        // OrderEquivalenceTest）；键关=本方法不经编排器=零生产行为变化。
        ChatBudgetStep.BudgetContext budget = compose(ctx.sessionId(), ctx.userId(), ctx.intent(),
                ctx.message(),
                mem == null ? null : mem.profileContext(),
                mem == null ? null : mem.historySection(),
                ctx.anchorSection(), ctx.anchorIds(), ctx.preferenceSection(), ctx.querySuffix());
        return ctx.withBudget(budget);
    }
}
