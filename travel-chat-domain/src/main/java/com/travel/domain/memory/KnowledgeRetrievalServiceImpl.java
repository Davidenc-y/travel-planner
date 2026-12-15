package com.travel.domain.memory;

import com.travel.memory.knowledge.RagQualityCounters;
import com.travel.common.util.JsonUtils;
import com.travel.domain.client.KnowledgeSearchPort;
import com.travel.domain.client.dto.SearchResultDTO;
import com.agentic.framework.core.content.ContentSanitizerPort;
import com.agentic.framework.trace.core.TraceContext;
import com.travel.domain.constraint.EnforcePolicy;
import com.travel.domain.constraint.StructQueryIntentService;
import com.travel.domain.constraint.StructQueryGate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import com.agentic.framework.core.observe.DegradationRecorder;

/**
 * 知识库预检索服务（F63）。
 *
 * <p>在聊天/行程输入组合前确定性调用 knowledge RAG，把候选景点注入上下文，
 * 不再依赖 LLM 自觉调用工具（TC-10 实测 attraction_filter 多次跳过工具）。</p>
 *
 * <p>M8-1：注入格式从「docId/title/80 字 snippet」升级为「结构化事实卡片」——
 * openHours/ticketPrice/recommendedDuration 等结构化字段随候选注入，
 * LLM 报出的门票/开放时间有库内事实可依，不再依赖 snippet 推断或训练数据；
 * snippet 降级为描述性补充（仍截断 SNIPPET_MAX）。null 字段不出现，
 * 语义为「知识库暂无该数据」（与 SearchResult null 语义约定一致）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeRetrievalServiceImpl implements KnowledgeRetrievalService {

    private static final int SNIPPET_MAX = 80;

    /** M8-2 数据来源说明段（M18-2 起外置 prompts/knowledge_source_note.st；null 字段=知识库暂无数据） */
    private static final String SOURCE_NOTE =
            com.travel.common.util.PromptFiles.get("knowledge_source_note");

    private final KnowledgeSearchPort knowledgeClient;

    /** RK-1：low-confidence-policy 注入策略（filter=滤除低置信候选；keep=旧全量注入行为） */
    private final RagInjectionPolicy injectionPolicy;

    /** RK-13/D-5：线上质量计数器（abstain/lowconf/degraded，fail-open） */
    private final RagQualityCounters ragQualityCounters;

    /**
     * CI-A1/E-151：检索出口消毒端口（P1 安全线）——候选卡片自由文本字段（name/description/
     * conflictNote）注入 prompt 前统一过 {@link ContentSanitizerPort#sanitize}（removal-only
     * never-ADD，bean 由 {@link MemorySanitizerWiring} 注册）。结构化短枚举/数值字段
     * （docId/city/type/dataSource/openHours/recommendedDuration/rating/ticketPrice）
     * 为指标通道受控面不包装。无开关键：结构性防线与七消毒面同构，回退=revert 单提交。
     */
    private final ContentSanitizerPort contentSanitizer;

    /** AG-2b：feign 失败话术开关（travel.rag.failure-note-enabled，默认 false=失败裸 "[]" 现状，E-33）；包级 setter 供测试（HybridRagStrategy 可选 setter 先例） */
    @org.springframework.beans.factory.annotation.Value("${travel.rag.failure-note-enabled:false}")
    private boolean failureNoteEnabled;

    /** CV-C9a：structquery shadow 探针挂接（optional 注入——服务缺位/mode=off=观测面零行为）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private StructQueryIntentService structQueryIntentService;

    void setFailureNoteEnabled(boolean v) {
        this.failureNoteEnabled = v;
    }

    /** CY-A5a：候选条数帽（travel.rag.candidates-top-k-cap，默认 50>10=既有调用零影响；
     *  @Value 字段带初始化值=直构测试拿到的就是缺省；包级 setter=单测直设面，E-189 断言随 b 切片测试交付）。 */
    @org.springframework.beans.factory.annotation.Value("${travel.rag.candidates-top-k-cap:50}")
    private int topKCap = 50;

    void setTopKCap(int v) {
        this.topKCap = v;
    }

    /** CY-A5b：城市级确定性候选开关（travel.rag.city-candidates.enabled，默认 true；false=旧行为）。 */
    @org.springframework.beans.factory.annotation.Value("${travel.rag.city-candidates.enabled:true}")
    private boolean cityCandidatesEnabled = true;

    /** CY-A5b：城市级候选条数（travel.rag.city-candidates.top-n，默认 20；运行时帽=再 min 20）。 */
    @org.springframework.beans.factory.annotation.Value("${travel.rag.city-candidates.top-n:20}")
    private int cityCandidatesTopN = 20;

    void setCityCandidatesEnabled(boolean v) {
        this.cityCandidatesEnabled = v;
    }

    void setCityCandidatesTopN(int v) {
        this.cityCandidatesTopN = v;
    }

    /**
     * 检索候选景点并返回紧凑 JSON 数组（结构化事实卡片）；
     * 失败/空返回 "[]"，不阻断流程。
     */
    public String retrieveCandidates(String query, int topK) {
        return retrieveCandidates(query, topK, false);
    }

    /** CY-A5b：探索面三参——exploratory=false=旧行为逐字。 */
    @Override
    public String retrieveCandidates(String query, int topK, boolean exploratory) {
        return retrieveCandidatesInternal(query, topK, null, exploratory);
    }

    /** CY-A5b：城市级确定性候选并入（纯函数便于单测，包级=测试取用面）——结构化卡在前、
     *  按类型轮流取（CULTURE、NATURE、其余，各桶内保序=评分降序到达序），最多 limit-2 张；
     *  再补语义检索结果里 docId 未出现的卡补到 limit。空 SQL 结果=原样返回语义卡。 */
    java.util.List<java.util.Map<String, Object>> mergeCityCandidates(
            List<Map<String, Object>> semantic, List<Map<String, Object>> cityCards, int limit) {
        List<Map<String, Object>> semanticSafe = semantic == null ? List.of() : semantic;
        if (cityCards == null || cityCards.isEmpty()) {
            return semanticSafe;
        }
        int sqlQuota = Math.max(0, limit - 2);
        Map<String, List<Map<String, Object>>> buckets = new LinkedHashMap<>();
        for (Map<String, Object> card : cityCards) {
            String t = String.valueOf(card.get("type"));
            String bucket = "CULTURE".equals(t) ? "CULTURE" : "NATURE".equals(t) ? "NATURE" : "OTHER";
            buckets.computeIfAbsent(bucket, k -> new ArrayList<>()).add(card);
        }
        List<Map<String, Object>> culture = buckets.getOrDefault("CULTURE", new ArrayList<>());
        List<Map<String, Object>> nature = buckets.getOrDefault("NATURE", new ArrayList<>());
        List<Map<String, Object>> other = buckets.getOrDefault("OTHER", new ArrayList<>());
        List<Map<String, Object>> rotated = new ArrayList<>();
        java.util.Set<Object> seen = new java.util.LinkedHashSet<>();
        int maxLen = Math.max(culture.size(), Math.max(nature.size(), other.size()));
        for (int i = 0; i < maxLen && rotated.size() < sqlQuota; i++) {
            if (i < culture.size() && rotated.size() < sqlQuota) {
                rotated.add(culture.get(i));
                seen.add(culture.get(i).get("docId"));
            }
            if (i < nature.size() && rotated.size() < sqlQuota) {
                rotated.add(nature.get(i));
                seen.add(nature.get(i).get("docId"));
            }
            if (i < other.size() && rotated.size() < sqlQuota) {
                rotated.add(other.get(i));
                seen.add(other.get(i).get("docId"));
            }
        }
        List<Map<String, Object>> out = new ArrayList<>(rotated);
        for (Map<String, Object> s : semanticSafe) {
            if (out.size() >= limit) {
                break;
            }
            if (seen.add(s.get("docId"))) {
                out.add(s);
            }
        }
        return out;
    }

    /** CY-A5b：SQL 行 → 候选卡（与候选卡片同键名；description 消毒后截 80 字）。 */
    private Map<String, Object> cityCard(Map<String, Object> row) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("docId", row.get("id"));
        String name = row.get("name") == null ? "" : String.valueOf(row.get("name"));
        c.put("name", contentSanitizer == null ? name : contentSanitizer.sanitize(name));
        putIfNotNull(c, "city", row.get("city"));
        putIfNotNull(c, "district", sanitizedText(row.get("district"))); // CY-F3 G-1
        putIfNotNull(c, "type", row.get("type"));
        // 审计修复：CY-F3 消毒三个自由文本字段时把评分写入一并删掉了（方案 G-1 只动三字段）——
        // 城市级候选卡缺评分，模型对这批候选无法按评分取舍；恢复（0=缺失语义不注入，与另两个卡片构造同口径）
        if (row.get("rating") instanceof Number n && n.doubleValue() > 0) {
            c.put("rating", row.get("rating"));
        }
        if (Boolean.TRUE.equals(row.get("freeEntry"))) {
            c.put("ticketPrice", 0);
        } else if (row.get("ticketPrice") instanceof Number p && p.doubleValue() > 0) {
            c.put("ticketPrice", row.get("ticketPrice"));
        }
        putIfNotNull(c, "openHours", sanitizedText(row.get("openHours"))); // CY-F3 G-1
        putIfNotNull(c, "recommendedDuration", sanitizedText(row.get("recommendedDuration"))); // CY-F3 G-1
        c.put("dataSource", "structquery");
        String desc = row.get("description") == null ? "" : String.valueOf(row.get("description"));
        desc = contentSanitizer == null ? desc : contentSanitizer.sanitize(desc);
        c.put("description", desc.length() > 80 ? desc.substring(0, 80) + "…" : desc);
        return c;
    }

    /** CW-C1：enforce 意图门开关（true=仅约束请求触发 enforceProbe；false=旧行为）。 */
    @org.springframework.beans.factory.annotation.Value("${travel.structquery.enforce.intent-gate-enabled:true}")
    private boolean enforceIntentGateEnabled = true;

    /** CW-C5a/C5b + 审计修复：分策略 enforce 开关与确定性 Spec 直入端口（optional 保持直构单测兼容）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.travel.domain.constraint.StructQueryProps structQueryProps;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.travel.domain.client.KnowledgeClient directKnowledgeClient;

    /** CN-D1b：约束检索主实现（spec=null=无参面逐字委托；filter/abstain/degrade 全复用）。 */
    @Override
    public String retrieveCandidatesWithConstraints(String query, int topK,
                                                    com.travel.domain.constraint.ConstraintSpec spec) {
        return retrieveCandidatesInternal(query, topK, spec, false);
    }

    /** CY-A5b：内部主实现（exploratory 仅影响城市级候选并入面）。 */
    private String retrieveCandidatesInternal(String query, int topK,
                                              com.travel.domain.constraint.ConstraintSpec spec,
                                              boolean exploratory) {
        try {
            // CV-C9b：enforce 面头插（mode=off/shadow=零行为走原链；enforce+OK 列表=跳过
            // rag/search 直用 SQL 回补结果；OK 聚合=事实段 JSON+routeHint=DIRECT〔trace 列〕；
            // 非 OK/fail 体/超时=enforceProbe 返 null=回退既有链〔fallback 计数+日志在服务面〕）
            // CV 审计修复（C9 实弹抓出）：首版直接调 enforceProbe **无模式判断**——off/shadow 也替换候选；
            // 此前"off 看起来是关的"只因内部令牌漏配令每次调用回退（令牌修复后 off 即强制生效）。
            // CX-C7（审计修正 2026-12-06）：两阶段门真正接入消费点。
            // 阶段一 decide=取数路径（DIRECT_SPEC 直入 / NL_PROBE 探针 / FALLBACK）；阶段二 settle=拿到应答后按
            // kind × 策略决定消费方式：FACTS=聚合事实段注入；REPLACE=SQL 行替换候选；FILTER_THEN_RANK=先走既有 RAG
            // 再以 SQL 命中 id 集硬过滤（交集为空回退 REPLACE，结构化字段以 SQL 值覆盖）；VERIFY=本批不实现，按
            // FALLBACK 处理并计数；FALLBACK=回既有链并记 structquery_fallback。
            // 原实现判断的 FACTS/REPLACE 是 settle 才会返回的决策，而 settle 全仓无调用方——四个策略开关端到端零行为。
            // 三开关全关（默认）维持既有 enforceProbe 路径零行为变化（非空即替换，不经结算）。
            java.util.Set<String> hardFilterIds = null;
            Map<String, Map<String, Object>> sqlRowsById = null;
            Map<String, Object> fallbackReplace = null;
            int[] hardFilterKept = new int[1];
            if (structQueryIntentService != null) {
                EnforcePolicy enforcePolicy = structQueryProps == null ? null : new EnforcePolicy(
                        structQueryProps.getEnforce().isAggregate(),
                        structQueryProps.getEnforce().isListOrdered(),
                        structQueryProps.getEnforce().isListCompleteFilter(),
                        structQueryProps.getEnforce().isVerifyOnTruncated());
                boolean policyActive = enforcePolicy != null && (enforcePolicy.aggregate()
                        || enforcePolicy.listOrdered() || enforcePolicy.listCompleteFilter());
                boolean aggregateIntent = hasAggregateTrigger(query);
                // 意图门：enforceIntentGateEnabled=true 时，有约束 spec、或聚合策略开且命中触发词，才进 enforce 面
                boolean intentAllowed = !enforceIntentGateEnabled || spec != null
                        || (policyActive && enforcePolicy.aggregate() && aggregateIntent);
                if (structQueryIntentService.mode() == StructQueryIntentService.Mode.ENFORCE && intentAllowed) {
                    String uid = null;
                    String rid = null;
                    if (com.agentic.framework.trace.core.TraceContext.active()) {
                        var h = com.agentic.framework.trace.core.TraceContext.current();
                        uid = h.trace.getUserId() == null ? null : String.valueOf(h.trace.getUserId());
                        rid = h.requestId;
                    }
                    StructQueryGate gate = policyActive ? new StructQueryGate(enforcePolicy) : null;
                    var decision = StructQueryGate.Decision.FALLBACK;
                    Map<String, Object> enforced = null;
                    if (gate != null) {
                        Map<String, Object> cMap = spec == null ? Map.of() : toConstraintMap(spec);
                        var d = gate.decide(query, Map.of(), cMap, structQueryIntentService.mode(), aggregateIntent);
                        decision = d.decision();
                        if (decision == StructQueryGate.Decision.DIRECT_SPEC
                                && d.spec() != null && directKnowledgeClient != null) {
                            try {
                                Map<String, Object> body = new LinkedHashMap<>();
                                body.put("entity", "attraction");
                                body.put("spec", d.spec());
                                body.put("userId", uid != null ? uid : "anonymous");
                                body.put("requestId", rid); // CY-C3：审计主体面透传（rid 作用域已声明）
                                var execResp = directKnowledgeClient.structQueryExecute(body);
                                if (execResp != null && execResp.getCode() == 200 && execResp.getData() != null
                                        && "OK".equals(execResp.getData().get("status"))) {
                                    enforced = execResp.getData();
                                }
                            } catch (Exception ex) {
                                log.warn("[StructQueryGate] DIRECT_SPEC execute 降级回落: {}", ex.getMessage());
                            }
                        } else if (decision == StructQueryGate.Decision.NL_PROBE) {
                            enforced = (uid != null || rid != null)
                                    ? structQueryIntentService.enforceProbe(query, Map.of(), java.util.Set.of(), uid, rid)
                                    : structQueryIntentService.enforceProbe(query, Map.of(), java.util.Set.of());
                        }
                    } else {
                        enforced = (uid != null || rid != null)
                                ? structQueryIntentService.enforceProbe(query, Map.of(), java.util.Set.of(), uid, rid)
                                : structQueryIntentService.enforceProbe(query, Map.of(), java.util.Set.of());
                    }
                    if (enforced != null) {
                        var settle = gate == null ? null : gate.settle(enforced);
                        var use = settle == null ? StructQueryGate.Decision.REPLACE : settle.decision();
                        if (use == StructQueryGate.Decision.VERIFY) {
                            use = StructQueryGate.Decision.FALLBACK;
                            DegradationRecorder.shared().record("structquery_verify_fallback");
                        }
                        if (use == StructQueryGate.Decision.FALLBACK) {
                            DegradationRecorder.shared().record("structquery_fallback");
                            log.info("[StructQueryGate] 结算回退既有链: kind={} reason={}", settle.kind(), settle.reason());
                        } else if (use == StructQueryGate.Decision.FILTER_THEN_RANK) {
                            sqlRowsById = indexRows(enforced.get("rows"));
                            hardFilterIds = new java.util.HashSet<>(sqlRowsById.keySet());
                            fallbackReplace = enforced;
                            log.info("[StructQueryGate] FILTER_THEN_RANK：既有 RAG 序上硬过滤 sqlIds={}", hardFilterIds.size());
                        } else {
                            return renderEnforced(enforced);
                        }
                    } else if (gate != null) {
                        DegradationRecorder.shared().record("structquery_fallback");
                        log.info("[StructQueryGate] 取数未得可用应答，回退既有链: decision={}", decision);
                    }
                }
            }
            // H-1：聊天/行程规划链路改走 auto 自主路由（原先硬编码 hybrid 旁路了三层路由系统）
            // CN-D1b：spec present → Port 第七方法六参（freeOnly 无参数位=悬空，QU 面承接；
            // null 参数 Feign 不发 query=服务端缺省零行为）
            var resp = (spec != null && spec.present())
                    ? knowledgeClient.searchWithConstraints("auto", query,
                            Math.max(1, Math.min(topK, topKCap)),
                            spec.ticketPriceMax() == null ? null : spec.ticketPriceMax().toPlainString(),
                            spec.ratingMin() == null ? null : spec.ratingMin().toPlainString(),
                            spec.openHoursAfter(), spec.openHoursBefore(),
                            spec.topN() == null ? null : String.valueOf(spec.topN()),
                            spec.sortBy(),
                            spec.freeOnly()) // CO-D1：传输落点接通（supersede CN-D1b QU 面承接裁定）
                    : knowledgeClient.search("auto", query, Math.max(1, Math.min(topK, topKCap)));
            // CY-A5b：城市级确定性候选（探索面才取；结构化端点任何异常/非 OK=sqlCards 空=零行为变化）
            java.util.List<java.util.Map<String, Object>> sqlCards = new ArrayList<>();
            if (exploratory && cityCandidatesEnabled && spec == null && directKnowledgeClient != null) {
                String routedCity = com.travel.domain.agent.support.DestinationContext.routed();
                if (routedCity != null && !routedCity.isBlank()) {
                    try {
                        String uid = "anonymous";
                        String rid = null;
                        if (com.agentic.framework.trace.core.TraceContext.active()) {
                            var h = com.agentic.framework.trace.core.TraceContext.current();
                            uid = h.trace.getUserId() == null ? "anonymous" : String.valueOf(h.trace.getUserId());
                            rid = h.requestId;
                        }
                        Map<String, Object> specBody = new LinkedHashMap<>();
                        Map<String, Object> inner = new LinkedHashMap<>();
                        Map<String, Object> predicate = new LinkedHashMap<>();
                        predicate.put("field", "city");
                        predicate.put("op", "EQ");
                        predicate.put("value", routedCity);
                        inner.put("predicates", List.of(predicate));
                        inner.put("topN", Math.min(cityCandidatesTopN, 20));
                        inner.put("sortBy", "rating");
                        inner.put("sortDesc", true);
                        specBody.put("entity", "attraction");
                        specBody.put("userId", uid);
                        specBody.put("requestId", rid);
                        specBody.put("spec", inner);
                        var cityResp = directKnowledgeClient.structQueryExecute(specBody);
                        if (cityResp != null && cityResp.getCode() == 200 && cityResp.getData() != null
                                && "OK".equals(cityResp.getData().get("status"))
                                && cityResp.getData().get("rows") instanceof List<?> rows) {
                            for (Object row : rows) {
                                if (row instanceof Map<?, ?> m) {
                                    @SuppressWarnings("unchecked")
                                    Map<String, Object> r = (Map<String, Object>) m;
                                    sqlCards.add(cityCard(r));
                                }
                            }
                        }
                    } catch (Exception cityEx) {
                        log.warn("[CityCandidates] 城市级结构化取数失败（零行为回退）: {}", cityEx.getMessage());
                    }
                }
            }
            if (resp == null || resp.getData() == null || resp.getData().isEmpty()) {
                if (fallbackReplace != null) {
                    log.info("[StructQueryGate] filter_then_rank_empty（既有链无候选）→ 回退 REPLACE");
                    return renderEnforced(fallbackReplace);
                }
                // CX 实弹修正（2026-12-07）：非 200 应答体（Sentinel 阻断/Feign 降级工厂的 50301）=knowledge
                // 不可用，不是"检索成功 0 条"。原并入下面的空结果分支：标 knowledge_empty 并注入拒答指引
                // （话术称知识库无相关内容）；2026-12-07 十路并发 9/10 被熔断拦截却只见"检索为空"判例。
                // 改与 feign 异常分支同款（瞬时故障策略：reason=knowledge_feign_fail）。
                if (resp == null || resp.getCode() != com.travel.common.result.R.CODE_OK) {
                    log.warn("[KnowledgeRetrieval] knowledge 不可用（非 200 应答体）: code={}, query={}",
                            resp == null ? null : resp.getCode(), com.travel.common.util.LogHash.of(query));
                    markDegraded(KnowledgeDegradationPolicy.TRANSIENT.degradedReason(), query);
                    ragQualityCounters.recordDegraded();
                    return KnowledgeDegradationPolicy.TRANSIENT.transientNote(failureNoteEnabled);
                }
                log.warn("[KnowledgeRetrieval] 检索为空: query={}", com.travel.common.util.LogHash.of(query));   // CX-B6（S-15）
                // AK-4b：降级字面量/话术收口至策略对象（reason/模板逐字等价，P0⑲ 挂接层）
                markDegraded(KnowledgeDegradationPolicy.EMPTY.degradedReason(), query);
                // AF 审计 AR-4（2026-09-28 实弹命中）：空结果原先裸返回 "[]"——auto 路由对离域查询
                // 按设计返回 0 条后，监督者 LLM 收到空候选仍按 PLANNING 形态生成，实测编造出
                // 知识库不存在的景点（"中科院物理研究所 评分4.7"）；与 all-low-confidence 路径
                // （rag_abstain_note）对齐，空结果同样注入拒答指引防幻觉。回滚=本分支改回 "[]"。
                ragQualityCounters.recordAbstain();
                DegradationRecorder.shared().record("knowledge_empty");
                return KnowledgeDegradationPolicy.EMPTY.abstainNote();
            }
            List<Map<String, Object>> compact = new ArrayList<>();
            int lowConfidenceDropped = 0;
            // CE-C1：被滤项单次遍历暂存（side list，非二次调用）——keep-top 兜底的数据源
            List<SearchResultDTO> filteredOut = new ArrayList<>();
            for (SearchResultDTO item : resp.getData()) {
                if (hardFilterIds != null && (item.docId() == null || !hardFilterIds.contains(item.docId()))) {
                    continue;   // FILTER_THEN_RANK：SQL 命中 id 集硬过滤，保留 RAG 语义序
                }
                hardFilterKept[0]++;
                // RK-1：filter 策略丢弃 RerankGate 标记的低置信候选（keep=旧全量注入行为）
                // AF-1a：两级阈值解耦——hard-filter=只丢 hard 级（soft 级保留注入）；filter=现状丢全部 lowConfidence
                boolean drop;
                if (injectionPolicy.isHardFilterEnabled()) {
                    drop = Boolean.TRUE.equals(item.hardLowConfidence()); // AF-1a：hard-filter 只丢 hard 级
                } else {
                    drop = injectionPolicy.isFilterEnabled() && Boolean.TRUE.equals(item.lowConfidence()); // 现状分支逐字保留
                }
                if (drop) {
                    lowConfidenceDropped++;
                    ragQualityCounters.recordLowConfidenceDropped(1);
                    filteredOut.add(item);
                    continue;
                }
                // BS-6a：DTO→本地 Map 转换（title→name 键映射维持）——下游 Map 消费零改动（P0㊿⁺ 中间层隔离）
                Map<String, Object> c = new LinkedHashMap<>();
                c.put("docId", item.docId());
                // CI-A1/E-151：自由文本经消毒端口（removal-only）
                c.put("name", contentSanitizer.sanitize(item.title()));
                // M8-1：结构化事实字段（null 不注入 = 知识库暂无该数据）
                putIfNotNull(c, "city", item.city());
                // CK-A2（G-14）：区/县事实字段注入——CJ-A3 第 19 键端到端链的最后一跳（DTO→卡片）；
                // V015 幻觉根因=卡片无 district，直答/监督者无从接地。方案同式的 address 注入
                // 搁置=P0⑩ 锚点冲突：SearchResultDTO 19 键无 address（编译不可达）+索引侧恒 null
                // （AttractionEnricher:30 javadoc；方案引 SearchResult:44-45 实为 district 注记），
                // 真注入需 DTO 第 20 键+knowledge 富化链=跨模块契约变更，移交审计裁决（状态文件搁置区）。
                putIfNotNull(c, "district", sanitizedText(item.district())); // CY-F3 G-1
                putIfNotNull(c, "type", item.type());
                putIfNotNull(c, "openHours", sanitizedText(item.openHours())); // CY-F3 G-1
                putIfNotNull(c, "recommendedDuration", sanitizedText(item.recommendedDuration())); // CY-F3 G-1
                // CS-B1（E-186）：0 值=W-1 缺失语义，不注入候选卡片（评测判分 0=不可见口径对齐）
                putIfPositive(c, "rating", item.rating());
                putIfNotNull(c, "dataSource", item.dataSource());
                // RK-8：冲突标注透传（null=无冲突不注入；CI-A1/E-151 自由文本经消毒端口）
                putIfNotNull(c, "conflictNote", contentSanitizer.sanitize(item.conflictNote()));
                // freeEntry=true 显式计 0 元，避免 LLM 对免费景点编造价格
                if (Boolean.TRUE.equals(item.freeEntry())) {
                    c.put("ticketPrice", 0);
                } else {
                    // CS-B1（E-186）：0 值=缺失语义不注入（freeEntry=TRUE 显式 0 元=显式事实非缺失，上方分支零改动不动）
                    putIfPositive(c, "ticketPrice", item.ticketPrice());
                }
                // CI-A1/E-151：snippet 先消毒后截断（消毒 removal-only，截断仍保证 ≤SNIPPET_MAX）
                String snippet = contentSanitizer.sanitize(item.snippet() == null ? "" : item.snippet());
                c.put("description", snippet.length() > SNIPPET_MAX
                        ? snippet.substring(0, SNIPPET_MAX) + "…" : snippet);
                if (sqlRowsById != null && item.docId() != null && sqlRowsById.containsKey(item.docId())) {
                    overrideStructured(c, sqlRowsById.get(item.docId()));   // FILTER_THEN_RANK：精确值优先
                }
                compact.add(c);
            }
            // CY-A5b：城市级确定性候选并入（结构化在前、类型轮换、语义补位到 limit）
            compact = mergeCityCandidates(compact, sqlCards, Math.max(1, Math.min(topK, topKCap)));
            if (hardFilterIds != null && hardFilterKept[0] == 0 && fallbackReplace != null) {
                log.info("[StructQueryGate] filter_then_rank_empty（交集为空）→ 回退 REPLACE");
                return renderEnforced(fallbackReplace);
            }
            // CV-C9a：structquery shadow 探针（mode=off 零行为；shadow=一行观测+计数不改答案；
            // 锚点=低置信过滤后的 kept 候选集=既有约束链候选面；观测面异常不阻断主链）
            if (structQueryIntentService != null) {
                try {
                    java.util.Set<String> keptIds = new java.util.HashSet<>();
                    for (Map<String, Object> c : compact) {
                        Object docId = c.get("docId");
                        if (docId != null) {
                            keptIds.add(String.valueOf(docId));
                        }
                    }
                    structQueryIntentService.shadowProbe(query, Map.of(), keptIds);
                } catch (Exception e) {
                    log.warn("[KnowledgeRetrieval] structquery shadow 探针异常（观测面不阻断主链）: {}",
                            e.getMessage());
                }
            }
            // RK-1：低置信过滤统计与全滤拒答语义（模板 rag_abstain_note 由 RK-2/A-3 落盘，同批推送）
            // AF 审计 AR-1（2026-09-28）：全滤拒答块原先只认 filter 态——hard-filter 态全丢时不注入
            // 拒答指引（幻觉防线缺口，flash R317 观察②裁决为缺陷）；两态统一纳入。
            if ((injectionPolicy.isFilterEnabled() || injectionPolicy.isHardFilterEnabled())
                    && lowConfidenceDropped > 0) {
                log.info("[RagInjection] lowConfidenceDropped={} kept={}", lowConfidenceDropped, compact.size());
                if (compact.isEmpty()) {
                    // CE-C1：全滤兜底（默认 keep-top=0=现行为逐字节等价）——被滤项最高分≥floor 才
                    // 取 top N 构建 lowConfidence 标注卡片+低置信提示注入；score<floor 仍走拒答
                    // 指引（离域免疫比 city 判定更强，AR-4 R4-2）。degradedReason 保持 FALLBACK
                    // 语义（候选全部低置信属实，兜底只是缓解），不记 abstain（未拒答）。
                    List<Map<String, Object>> rescued = keptCardsFromDropped(filteredOut, injectionPolicy);
                    if (rescued != null) {
                        if (TraceContext.active()) {
                            TraceContext.current().degradedReason =
                                    KnowledgeDegradationPolicy.FALLBACK.degradedReason();
                        }
                        ragQualityCounters.recordLowConfidenceKept(rescued.size());
                        log.info("[RagInjection] all-filtered keep-top rescued={} floor={}",
                                rescued.size(), injectionPolicy.getAllFilteredFloor());
                        // 低置信提示拼接注入段头部（外置模板，PromptFiles 缺失快速失败）
                        String notice = com.travel.common.util.PromptFiles.get("low_confidence_notice");
                        return SOURCE_NOTE + "\n" + notice + JsonUtils.toJson(rescued);
                    }
                    // 全部低置信 → 拒答语义：空资料 + 拒答指引，并按既有降级方式记录原因
                    if (TraceContext.active()) {
                        TraceContext.current().degradedReason =
                                KnowledgeDegradationPolicy.FALLBACK.degradedReason();
                    }
                    ragQualityCounters.recordAbstain();
                    return KnowledgeDegradationPolicy.FALLBACK.abstainNote();
                }
            }
            log.info("[KnowledgeRetrieval] 候选景点 {} 条: query={}", compact.size(), com.travel.common.util.LogHash.of(query));   // CX-B6（S-15）
            // M8-2：候选 JSON 前追加数据来源说明（一次改动同时覆盖聊天与行程图注入路径）
            String json = JsonUtils.toJson(compact);
            // M8-4：含 web_enrich 时追加低置信度提示（仅动态拼接，无则零开销）
            boolean hasWebEnrich = compact.stream()
                    .anyMatch(c -> "web_enrich".equals(c.get("dataSource")));
            if (hasWebEnrich) {
                // M18-2：低置信提示外置 prompts/web_enrich_notice.st
                json += com.travel.common.util.PromptFiles.get("web_enrich_notice");
            }
            // RK-8：存在冲突标注时追加冲突呈现段（rag_conflict_note，{conflicts}="名称：提示"逐行）
            String conflicts = compact.stream()
                    .filter(c -> c.get("conflictNote") != null)
                    .map(c -> c.get("name") + "：" + c.get("conflictNote"))
                    .collect(Collectors.joining("\n"));
            if (!conflicts.isEmpty()) {
                json += com.travel.common.util.PromptFiles.get("rag_conflict_note")
                        .replace("{conflicts}", conflicts);
            }
            return SOURCE_NOTE + "\n" + json;
        } catch (Exception e) {
            log.warn("[KnowledgeRetrieval] 检索失败，降级空候选: {}", e.getMessage());
            markDegraded(KnowledgeDegradationPolicy.TRANSIENT.degradedReason(), query);
            ragQualityCounters.recordDegraded();
            // AG-2b：失败话术分离（G4）——feign 异常=瞬时故障，与空结果的"相关度过低"拒答话术
            // 语义不同；默认 false 维持裸 "[]" 现状（E-33），开启后注入 transient 指引防监督者
            // LLM 在无知识段时编造景点（AF 审计 AR-4 幻觉链的失败路径补面）。
            return KnowledgeDegradationPolicy.TRANSIENT.transientNote(failureNoteEnabled);
        }
    }

    /** CX-C6：enforce 应答 → 注入文本（truncated/不完整 → 追加提示行，N 取列表行数而非含聚合行的总数）。 */
    private String renderEnforced(Map<String, Object> enforced) {
        List<Map<String, Object>> facts = enforceFacts(enforced);
        log.info("[StructQueryEnforce] 候选/事实替换生效 entries={} (跳过 rag/search 约束调用)", facts.size());
        String sqNote = SOURCE_NOTE;
        if (Boolean.TRUE.equals(enforced.get("truncated")) || Boolean.FALSE.equals(enforced.get("complete"))) {
            sqNote += "\n（结构化查询结果不完整：仅返回前 " + rowsOf(enforced.get("rows")).size()
                    + " 条或候选集被截断，请提示用户缩小范围）";
        }
        return sqNote + "\n" + JsonUtils.toJson(facts);
    }

    /** CX-C6：SQL 行 → 卡片（与 RAG 卡片同键名：district/recommendedDuration/description 在位；description 消毒后截断）。 */
    private List<Map<String, Object>> enforceFacts(Map<String, Object> enforced) {
        List<Map<String, Object>> facts = new ArrayList<>();
        for (Map<String, Object> row : rowsOf(enforced.get("rows"))) {
            Map<String, Object> card = new LinkedHashMap<>();
            putIfNotNull(card, "docId", row.get("id"));
            putIfNotNull(card, "name", row.get("name"));
            putIfNotNull(card, "city", row.get("city"));
            putIfNotNull(card, "district", sanitizedText(row.get("district"))); // CY-F3 G-1
            putIfNotNull(card, "type", row.get("type"));
            putIfNotNull(card, "openHours", sanitizedText(row.get("openHours"))); // CY-F3 G-1
            putIfNotNull(card, "recommendedDuration", sanitizedText(row.get("recommendedDuration"))); // CY-F3 G-1
            // CS-B1（E-186）同口径：0 值=缺失不注入；freeEntry=true 显式计 0 元
            if (Boolean.TRUE.equals(row.get("freeEntry"))) {
                card.put("ticketPrice", 0);
            } else {
                putIfPositive(card, "ticketPrice", number(row.get("ticketPrice")));
            }
            putIfPositive(card, "rating", number(row.get("rating")));
            Object desc = row.get("description");
            if (desc != null) {
                String d = contentSanitizer.sanitize(String.valueOf(desc));
                card.put("description", d.length() > SNIPPET_MAX ? d.substring(0, SNIPPET_MAX) + "…" : d);
            }
            card.put("dataSource", "structquery");
            facts.add(card);
        }
        for (Map<String, Object> a : rowsOf(enforced.get("aggregate"))) {
            // 聚合事实段（struct_query_facts）：{key,value,count} 直出面
            Map<String, Object> fact = new LinkedHashMap<>();
            fact.put("key", a.get("key"));
            fact.put("value", a.get("value"));
            fact.put("count", a.get("count"));
            facts.add(fact);
        }
        return facts;
    }

    private static Number number(Object v) {
        return v instanceof Number n ? n : null;
    }

    private static List<Map<String, Object>> rowsOf(Object rows) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (rows instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> m) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    m.forEach((k, v) -> row.put(String.valueOf(k), v));
                    out.add(row);
                }
            }
        }
        return out;
    }

    private static Map<String, Map<String, Object>> indexRows(Object rows) {
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        for (Map<String, Object> row : rowsOf(rows)) {
            if (row.get("id") != null) {
                out.put(String.valueOf(row.get("id")), row);
            }
        }
        return out;
    }

    /** FILTER_THEN_RANK：SQL 命中行带结构化字段 → 以 SQL 值覆盖卡片同名字段（精确优先）。 */
    private static void overrideStructured(Map<String, Object> card, Map<String, Object> row) {
        for (String k : List.of("ticketPrice", "rating", "openHours", "recommendedDuration")) {
            if (row.get(k) != null) {
                card.put(k, row.get(k));
            }
        }
        if (Boolean.TRUE.equals(row.get("freeEntry"))) {
            card.put("ticketPrice", 0);
        }
    }

    /** M8-2：检索降级可观测——chat-domain 侧以 t_agent_trace DEGRADED 状态标注（trace 开启时） */
    private static void markDegraded(String reason, String query) {
        if (TraceContext.active()) {
            TraceContext.current().degradedReason = reason;
        }
        log.warn("[KnowledgeRetrieval] 检索降级事件: reason={}, query={}", reason, com.travel.common.util.LogHash.of(query));   // CX-B6（S-15）
    }

    /** 值为 null 时不注入（null = 知识库暂无该数据，prompt 内已约定该语义） */
    private static void putIfNotNull(Map<String, Object> c, String key, Object value) {
        if (value != null) {
            c.put(key, value);
        }
    }

    /** CY-F3 G-1：自由文本字段消毒包装（null 直通；端口缺位=原样=旧行为——非 Spring 直构单测零影响）。 */
    private Object sanitizedText(Object v) {
        if (v == null) {
            return null;
        }
        String s = String.valueOf(v);
        return contentSanitizer == null ? s : contentSanitizer.sanitize(s);
    }

    /** CX-C7b：聚合意图触发判定——词表键 travel.structquery.enforce.aggregate-trigger-words（缺省空=不放宽）；
     *  任一触发词出现在本轮 query 即视为聚合意图。 */
    private boolean hasAggregateTrigger(String query) {
        if (structQueryProps == null || query == null || query.isBlank()) {
            return false;
        }
        for (String w : structQueryProps.getEnforce().getAggregateTriggerWords()) {
            if (w != null && !w.isBlank() && query.contains(w.trim())) {
                return true;
            }
        }
        return false;
    }

    /** CW-C5a + 审计修复：ConstraintSpec → SpecFromConstraint 入参 Map（零 LLM 确定性映射用）。
     *  说明：ConstraintSpec 不携带城市，故本映射不含 city——确定性 Spec 的 city EQ 仅在 spec 增城市字段后可得。 */
    private static Map<String, Object> toConstraintMap(com.travel.domain.constraint.ConstraintSpec spec) {
        Map<String, Object> m = new LinkedHashMap<>();
        // CX-C7：请求级目的地（DestinationContext 为 ThreadLocal，仅生产者线程内有效；未设置=不带 city 谓词）
        String routedCity = com.travel.domain.agent.support.DestinationContext.routed();
        if (routedCity != null && !routedCity.isBlank()) {
            m.put("city", routedCity);
        }
        if (spec.ticketPriceMax() != null) {
            m.put("ticketPriceMax", spec.ticketPriceMax());
        }
        if (spec.ratingMin() != null) {
            m.put("ratingMin", spec.ratingMin());
        }
        if (Boolean.TRUE.equals(spec.freeOnly())) {
            m.put("freeOnly", Boolean.TRUE);
        }
        if (spec.topN() != null) {
            m.put("topN", spec.topN());
        }
        if (spec.sortBy() != null && !spec.sortBy().isBlank()) {
            m.put("sortBy", spec.sortBy());
        }
        // CX-C7（B6 补全）：openHours 双条件透传（SpecFromConstraint 自身映射）
        if (spec.openHoursAfter() != null && !spec.openHoursAfter().isBlank()) {
            m.put("openHoursAfter", spec.openHoursAfter());
        }
        if (spec.openHoursBefore() != null && !spec.openHoursBefore().isBlank()) {
            m.put("openHoursBefore", spec.openHoursBefore());
        }
        return m;
    }

    /** CS-B1（E-186 评测语义对齐律）：0 值=W-1 缺失语义，不注入候选卡片——与评测判分
     * 上下文渲染口径（0/0.0/False=缺失不渲染）对齐；真实正值照注。 */
    private static void putIfPositive(Map<String, Object> c, String key, Number value) {
        if (value == null || value.doubleValue() <= 0d) {
            return;
        }
        c.put(key, value);
    }

    /**
     * CE-C1：全滤兜底卡片构建——keepTop&gt;0 且被滤项最高分≥floor 时，取 score 最高的
     * keepTop 条构建 compact 卡片（卡片新增 {@code lowConfidence: true} 标注键；
     * SearchResultDTO 18 键对外契约零变，score 取自 DTO 既有字段）；条件不满足返回
     * null=走原拒答路径。卡片构建与主循环同形（有意不复用主循环代码=默认 0 行为面零扰动）。
     */
    private List<Map<String, Object>> keptCardsFromDropped(List<SearchResultDTO> dropped,
                                                           RagInjectionPolicy policy) {
        int keepTop = policy.getAllFilteredKeepTop();
        if (keepTop <= 0 || dropped.isEmpty()) {
            return null;
        }
        double topScore = dropped.stream().mapToDouble(SearchResultDTO::score).max().orElse(0);
        if (topScore < policy.getAllFilteredFloor()) {
            return null;
        }
        List<SearchResultDTO> picked = dropped.stream()
                .sorted(java.util.Comparator.comparingDouble(SearchResultDTO::score).reversed())
                .limit(keepTop)
                .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        List<Map<String, Object>> kept = new ArrayList<>();
        for (SearchResultDTO item : picked) {
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("docId", item.docId());
            // CI-A1/E-151：兜底卡片与主循环同形消毒（自由文本三字段）
            c.put("name", contentSanitizer.sanitize(item.title()));
            putIfNotNull(c, "city", item.city());
            putIfNotNull(c, "type", item.type());
            putIfNotNull(c, "openHours", item.openHours());
            putIfNotNull(c, "recommendedDuration", item.recommendedDuration());
            putIfNotNull(c, "rating", item.rating());
            putIfNotNull(c, "dataSource", item.dataSource());
            putIfNotNull(c, "conflictNote", contentSanitizer.sanitize(item.conflictNote()));
            if (Boolean.TRUE.equals(item.freeEntry())) {
                c.put("ticketPrice", 0);
            } else {
                putIfNotNull(c, "ticketPrice", item.ticketPrice());
            }
            String snippet = contentSanitizer.sanitize(item.snippet() == null ? "" : item.snippet());
            c.put("description", snippet.length() > SNIPPET_MAX
                    ? snippet.substring(0, SNIPPET_MAX) + "…" : snippet);
            c.put("lowConfidence", true);
            kept.add(c);
        }
        return kept;
    }
}
