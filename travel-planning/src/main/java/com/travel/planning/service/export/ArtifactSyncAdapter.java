package com.travel.planning.service.export;

import com.travel.planning.service.ItineraryDetailCache;
import com.travel.planning.service.itinerary.ItineraryPersistenceService;
import com.travel.planning.service.ItineraryWritebackProperties;
import com.travel.planning.service.export.MindmapGenerator;

import com.travel.planning.service.export.ItineraryVersionService;

import com.travel.planning.service.itinerary.ItinerarySliceWriter;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.travel.common.entity.itinerary.Itinerary;
import com.travel.common.dto.ItineraryResponseDTO;
import com.travel.common.enums.ItineraryStatus;
import com.travel.common.util.JsonUtils;
import com.travel.domain.workflow.ArtifactSyncPort;
import com.travel.planning.repository.ItineraryMapper;
import com.travel.planning.service.writeback.ExplicitInputParser;
import com.travel.planning.event.WritebackEventPublisher;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.math.BigDecimal;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * M13-2c：ArtifactSyncPort 的 planning 实现。
 *
 * <p>职责链：按 session_id 找最近行程 → REFINE 回写（合并 routePlan 后走
 * {@code ItineraryPersistenceService.updateCompleted}，自动触发版本 v+1 与 diff）；
 * 无关联行程 → 解析用户输入元数据（目的地/天数）创建一等行程资产。
 * 任一步失败仅 WARN 并返回 empty（观测不阻断聊天）。</p>
 */
@Slf4j
@Component
public class ArtifactSyncAdapter implements ArtifactSyncPort {

    private final ItineraryMapper itineraryMapper;
    private final ItineraryPersistenceService persistenceService;
    private final ItinerarySliceWriter sliceWriter;
    /** M15-3：聊天建行程/REFINE 时确定性生成思维导图（避免新版 mindmap 丢失） */
    private final MindmapGenerator mindmapGenerator;
    /** M18-2：解析词表/算法迁 ItineraryWritebackProperties（默认值=原字面量，可 yml 覆盖） */
    private final ItineraryWritebackProperties parseProps;
    /** R1.1：回写确定性解析器（方法体自本类原样迁出 writeback/ExplicitInputParser，行为与文案零变更） */
    private final ExplicitInputParser explicitInputParser;
    /** M23（P-D/E2）+ M20-1：锚定读取与行为画像重算——MM-1b.1 收编改走记忆门面。 */
    private final com.travel.memory.facade.MemoryFacade memoryFacade;


    /** M11-1 版本服务（可选；缺失时首次创建不记快照，不影响主流程） */
    private ItineraryVersionService versionService;

    /** HC-3-fix：详情读缓存失效挂钩（可选注入；缺省/停用时为 null，直接跳过） */
    private ItineraryDetailCache itineraryDetailCache;

    /** HC-5：writeback 异步削峰开关（默认 true=ETL 类副作用走 Stream 异步；false 回同步路径，观察期回退用） */
    @Value("${perf.writeback-async.enabled:true}")
    private boolean writebackAsyncEnabled = true;

    /** HC-5：writeback 事件发布器（可选注入；缺省时回退同步路径） */
    private WritebackEventPublisher writebackEventPublisher;

    @Value("${travel.chat.supervisor.itinerary-writeback.create-on-chat:true}")
    private boolean createOnChat = true;

    /** CM-B2b：写回意图守门三键（E-164；默认值=类内同侪双面模式）。CM-audit1 谜面终钉（E-168 家族第 5 例）：
     *  yml 流列表键被 YamlPropertySourceLoader 展平为 {@code words[0..n]} 索引项——聚合标量键不存在，
     *  {@code @Value("${key}")} 占位符不可解析（恒落类内默认）而 Binder 聚合索引项故绑定可见；
     *  布尔键为标量故当时可解析——非后处理器可见性异常、非 jar 专有（单测直构不经 @Value 处理=盲区）。
     *  终修=yml 两键改标量逗号串（AttractionEnricher 同款先例）→聚合键在位=@Value 运行时真读 yml；
     *  值等价锁（KeyChainTest）防 yml/代码双源漂移。enabled=false 一键回退=铁律 7。
     *  独立成表理由（02 披露）：既有 heuristics.change/intents.REFINE 不含"增加/删除/加入"等编辑动词——
     *  复用会把真实修改请求误挡；写回证据≠分类启发，语义不同故分表；不收裸"换"（防"换乘"误判）。 */
    @Value("${travel.chat.supervisor.writeback.intent-guard.enabled:true}")
    private boolean intentGuardEnabled;

    @Value("${travel.chat.supervisor.writeback.intent-guard.itinerary-words}") // CO-F3：删默认=E-175 取③（键恒可达，chat yml 经 EPP 双进程共载）
    private java.util.List<String> intentGuardItineraryWords = java.util.List.of();

    @Value("${travel.chat.supervisor.writeback.intent-guard.mutation-words}") // CO-F3：删默认=E-175 取③
    private java.util.List<String> intentGuardMutationWords = java.util.List.of();

    /** CM-B2b：直构测试赋值面（@Value 字段 Spring 路径注入；setDegradeRerunForTest 同款先例）。 */
    void setIntentGuardEnabledForTest(boolean enabled) {
        this.intentGuardEnabled = enabled;
    }

    void setIntentGuardWordsForTest(java.util.List<String> itineraryWords,
                                    java.util.List<String> mutationWords) {
        this.intentGuardItineraryWords = itineraryWords;
        this.intentGuardMutationWords = mutationWords;
    }

    /** CM-B2b：守门证据判定（逐词 contains；空输入/空表=无证据）。 */
    private static boolean containsAny(String input, java.util.List<String> words) {
        if (input == null || input.isBlank() || words == null) {
            return false;
        }
        for (String w : words) {
            if (w != null && !w.isBlank() && input.contains(w)) {
                return true;
            }
        }
        return false;
    }

    /** CW-B3：写回证据纯函数——显式词 OR（增量推荐 AND 候选有新增）。 */
    private record WritebackEvidence(boolean explicit, boolean additiveRecommend, boolean candidateDelta) {
        boolean shouldWrite() {
            return explicit || (additiveRecommend && candidateDelta);
        }
    }

    /** CW-B3：候选 routePlan 相对现有行程 content 是否存在新增景点名。 */
    private static boolean hasCandidateDelta(String routePlanJson, String existingContent) {
        java.util.Set<String> candidateNames = extractAttractionNamesFromJson(routePlanJson);
        if (candidateNames.isEmpty()) {
            return false;
        }
        java.util.Set<String> existingNames = extractAttractionNamesFromJson(existingContent);
        for (String name : candidateNames) {
            if (!existingNames.contains(name)) {
                return true;
            }
        }
        return false;
    }

    private static java.util.Set<String> extractAttractionNamesFromJson(String json) {
        if (json == null || json.isBlank()) {
            return java.util.Set.of();
        }
        try {
            com.fasterxml.jackson.databind.JsonNode root = com.travel.common.util.JsonUtils.getMapper().readTree(json);
            java.util.Set<String> names = new java.util.LinkedHashSet<>();
            collectAttractionNames(root.path("days"), names);
            collectAttractionNames(root.path("dayPlans"), names);
            collectAttractionNames(root.path("routePlan").path("days"), names);
            return names;
        } catch (Exception ignored) {
            return java.util.Set.of();
        }
    }

    private static void collectAttractionNames(com.fasterxml.jackson.databind.JsonNode daysNode,
                                               java.util.Set<String> out) {
        if (daysNode == null || !daysNode.isArray()) {
            return;
        }
        for (com.fasterxml.jackson.databind.JsonNode day : daysNode) {
            com.fasterxml.jackson.databind.JsonNode attrs = day.path("attractions");
            if (attrs.isArray()) {
                for (com.fasterxml.jackson.databind.JsonNode attr : attrs) {
                    String name = attr.path("name").asText(null);
                    if (name != null && !name.isBlank()) {
                        out.add(name.trim());
                    }
                }
            }
        }
    }

    @Autowired(required = false)
    public void setItineraryVersionService(ItineraryVersionService versionService) {
        this.versionService = versionService;
    }

    @Autowired(required = false)
    public void setItineraryDetailCache(ItineraryDetailCache itineraryDetailCache) {
        this.itineraryDetailCache = itineraryDetailCache;
    }

    @Autowired(required = false)
    public void setWritebackEventPublisher(WritebackEventPublisher writebackEventPublisher) {
        this.writebackEventPublisher = writebackEventPublisher;
    }

    /** S-D0（A 案）：按桥传幂等键反查行程 id（uk_client_request_id 唯一，只读 LIMIT 1）。 */
    @Override
    public Optional<Long> findItineraryIdByClientRequestId(String clientRequestId) {
        if (clientRequestId == null || clientRequestId.isBlank()) {
            return Optional.empty();
        }
        Itinerary hit = itineraryMapper.selectOne(new QueryWrapper<Itinerary>()
                .eq("client_request_id", clientRequestId)
                .last("LIMIT 1"));
        return hit == null ? Optional.empty() : Optional.of(hit.getId());
    }

    /** R1.1：显式构造器（MM-1b.1 收编：原末两参 SessionAnchorStore/BehaviorProfileService 合并为 MemoryFacade）。 */
    public ArtifactSyncAdapter(ItineraryMapper itineraryMapper,
                                    ItineraryPersistenceService persistenceService,
                                    ItinerarySliceWriter sliceWriter,
                                    MindmapGenerator mindmapGenerator,
                                    ItineraryWritebackProperties parseProps,
                                    com.travel.memory.facade.MemoryFacade memoryFacade,
                                    com.travel.common.config.ChatWordLists chatWordLists) {
        this.itineraryMapper = itineraryMapper;
        this.persistenceService = persistenceService;
        this.sliceWriter = sliceWriter;
        this.mindmapGenerator = mindmapGenerator;
        this.parseProps = parseProps;
        this.memoryFacade = memoryFacade;
        this.explicitInputParser = new ExplicitInputParser(parseProps, chatWordLists);
    }

    /**
     * M20-1：成功建行程/建版后异步触发行为画像重算（chat 路径补挂，此前仅 /generate 与
     * /resume 触发；重算无 LLM、有界查询 + 单飞，失败静默）。
     */
    private void triggerBehaviorRecompute(Long userId) {
        if (userId == null || userId <= 0) {
            return;
        }
        // CX-H6（D11）：异步重算改走命名执行器（原 runAsync 无执行器=公共池）
        java.util.concurrent.CompletableFuture.runAsync(
                        () -> memoryFacade.recomputeBehaviorIfEnabled(userId),
                        com.agentic.framework.core.exec.AgenticExecutors.sharedVirtual("artifact-sync-async"))
                .whenComplete((v, e) -> {
                    if (e != null) {
                        log.warn("[BehaviorProfile] 聊天回写后重算触发失败（不影响主流程）: userId={}, error={}",
                                userId, e.getMessage());
                    }
                });
    }

    @Override
    public Optional<Long> syncAfterPlanning(Long userId, String sessionId,
                                            String userInput, String routePlanJson,
                                            String budgetJson, String clientRequestId) {
        return doSync(userId, sessionId, userInput, routePlanJson, budgetJson, clientRequestId, null);
    }

    /** CM-B2b：带意图重载（intent=null=不守门；守门只在 doSync 的 refine 覆写分支判定）。 */
    @Override
    public Optional<Long> syncAfterPlanning(Long userId, String sessionId,
                                            String userInput, String routePlanJson,
                                            String budgetJson, String clientRequestId,
                                            com.travel.common.config.ChatIntent intent) {
        return doSync(userId, sessionId, userInput, routePlanJson, budgetJson, clientRequestId, intent);
    }

    private Optional<Long> doSync(Long userId, String sessionId,
                                  String userInput, String routePlanJson,
                                  String budgetJson, String clientRequestId,
                                  com.travel.common.config.ChatIntent intent) {
        if (sessionId == null || sessionId.isBlank()
                || routePlanJson == null || routePlanJson.isBlank()
                || !validRoutePlan(routePlanJson)) {
            return Optional.empty();
        }
        try {
            // M28-11：解析输入纯净化——writeback 的确定性解析（party/budget/days/目的地）
            // 必须基于"用户显式输入"（【本轮偏好约束】段 + 【当前问题】尾段），不得基于
            // 含画像/行为特征/历史对话的完整组装文本。实证（2026-09-08 09:36）：
            // 画像"常见同行：家庭"混入 parseParty → 未提同行人的新会话凭空写入
            // party=家庭；REFINE"同行人改成情侣"时"家庭"词又抢先命中 → 列不更新，
            // preferenceSync 回写前端偏好标签恒为"家庭"（与聊天回答口径分裂）。
            String explicitInput = explicitInputParser.extractExplicitInput(userInput);
            // CM-F3（v1.3 差异点⓪）：PRECISE_CONSTRAINT 写回证据门——两面（锚定 refine 与
            // 非锚定新建）均须【当前问题】含 B2b 同一 evidence 词（复用 intent-guard 两表与
            // containsAny 判定，零新词表）：「推荐3个4.5分以上的免费景点」=筛选推荐不建版；
            // 「规划苏州2日游门票不超过100」=建版。总闸 false 时该意图不产生=零行为。
            if (intent == com.travel.common.config.ChatIntent.PRECISE_CONSTRAINT && intentGuardEnabled
                    && !containsAny(explicitInput, intentGuardItineraryWords)
                    && !containsAny(explicitInput, intentGuardMutationWords)) {
                log.info("[ItineraryWriteback] skip precise-constraint: no itinerary/mutation evidence: sessionId={}",
                        sessionId);
                return java.util.Optional.empty();
            }
            Itinerary existing = findLatestBySession(sessionId,
                    memoryFacade.getAnchors(sessionId));
            if (existing != null) {
                if (!userId.equals(existing.getUserId())) {
                    log.warn("[ItineraryWriteback] 会话行程归属不符，跳过回写: sessionId={}", sessionId);
                    return Optional.empty();
                }
                // BX-1a（F-1）：锚定跨城守卫——本轮显式目的地与锚定城不同→新建行程（锚定
                // 不动，禁 refine 覆写锚定城；2026-10-20 E2E 实证西安锚定被"兰州1日游"
                // refine 串城）。基于 M28-11 纯净化 explicitInput（防画像污染误判）；
                // 本轮解析不出目的地（null/空）=现状 refine 语义不变。
                String anchorDest = existing.getDestination();
                String turnDest = explicitInputParser.parseDestination(explicitInput);
                if (anchorDest != null && turnDest != null && !turnDest.isBlank()
                        && !turnDest.equals(anchorDest)) {
                    Optional<Long> created = createFromChat(userId, sessionId, explicitInput, userInput,
                            routePlanJson, budgetJson, clientRequestId, intent);
                    created.ifPresent(id -> triggerBehaviorRecompute(userId));
                    return created;
                }
                // CM-B2b / CW-B3（#139）：写回意图守门——仅 refine 覆写分支（existing!=null 且过跨城守卫后）。
                // legacy=仅文本含行程/修改词；additive-delta=地点名词×增量词 且 候选相对现有行程有新增。
                if (intent == com.travel.common.config.ChatIntent.PLANNING && intentGuardEnabled) {
                    boolean explicit = containsAny(explicitInput, intentGuardItineraryWords)
                            || containsAny(explicitInput, intentGuardMutationWords);
                    if (!explicit && parseProps != null
                            && "additive-delta".equals(parseProps.getWritebackEvidenceMode())) {
                        boolean additiveRecommend = containsAny(explicitInput, parseProps.getWritebackEvidencePlaceWords())
                                && containsAny(explicitInput, parseProps.getWritebackEvidenceAdditiveWords());
                        boolean candidateDelta = additiveRecommend
                                && hasCandidateDelta(routePlanJson, existing.getContent());
                        if (!new WritebackEvidence(false, additiveRecommend, candidateDelta).shouldWrite()) {
                            log.info("[ItineraryWriteback] skip refine: no itinerary/mutation evidence (additive={}, delta={}): sessionId={}",
                                    additiveRecommend, candidateDelta, sessionId);
                            return Optional.empty();
                        }
                        explicit = true;
                    }
                    if (!explicit) {
                        log.info("[ItineraryWriteback] skip refine: no itinerary/mutation evidence: sessionId={}",
                                sessionId);
                        return Optional.empty();
                    }
                }
                Optional<Long> refined = refine(existing, sessionId, explicitInput, routePlanJson, budgetJson);
                refined.ifPresent(id -> triggerBehaviorRecompute(userId));
                return refined;
            }
            if (!createOnChat) {
                return Optional.empty();
            }
            Optional<Long> created = createFromChat(userId, sessionId, explicitInput, userInput, routePlanJson, budgetJson, clientRequestId, intent);
            created.ifPresent(id -> triggerBehaviorRecompute(userId));
            return created;
        } catch (Exception e) {
            log.warn("[ItineraryWriteback] 行程回写失败（静默降级）: sessionId={}, error={}",
                    sessionId, e.getMessage());
            return Optional.empty();
        }
    }

    private Optional<Long> refine(Itinerary current, String sessionId, String userInput,
                                  String routePlanJson, String budgetJson) {
        CostedContent merged = mergeContent(
                current.getContent(), routePlanJson, budgetJson);
        String mindmapData = buildMindmap(current, merged.content());
        // M28-7：本轮有效约束先解析（未提及=null）——vN 版本快照必须记录"本轮后"的约束值，
        // 而版本记录发生在 applyRefinedConstraints 之前，故显式传参而非回退读列
        java.math.BigDecimal refineBudget = explicitInputParser.parseBudget(userInput);
        // CN-B2a：refine snapDays 同序——routePlan days 长度为主源（E-173），>0 覆盖正则面
        int routePlanDays = explicitInputParser.parseDaysFromRoutePlan(routePlanJson);
        Integer refineDays = routePlanDays > 0 ? routePlanDays : explicitInputParser.parseDays(userInput);
        String refineStart = explicitInputParser.extractStartDate(routePlanJson);
        // M28-9：同行人确定性解析（"同行改成情侣"→情侣；未提及 null 不覆盖）
        String refineParty = explicitInputParser.parseParty(userInput);
        java.math.BigDecimal snapBudget = refineBudget != null ? refineBudget : current.getBudget();
        Integer snapDays = refineDays != null && refineDays > 0 ? refineDays : current.getDays();
        String snapStart = refineStart != null ? refineStart : current.getStartDate();
        int rows = persistenceService.updateCompleted(
                current.getId(),
                ItineraryStatus.GENERATED.name(),
                merged.content(),
                mindmapData,
                merged.estimatedCost(),
                snapDays, snapBudget, snapStart);
        if (rows <= 0) {
            return Optional.empty();
        }
        // M26-F1：用本轮确定性解析更新约束列（预算改成 5000 → t_itinerary.budget=5000；
        // 天数变更同理；未提及的字段保持原值）——行程详情页预算展示与偏好回写的数据源
        // M28-3：出发日期改从 routePlan 首日提取（"从9月20日开始"→LLM 输出首日 2026-09-20）
        // M28-12：兴趣确定性解析（"多安排美食和亲子项目"→["美食","亲子"]；未提及 null 不覆盖）
        applyRefinedConstraints(current, refineBudget, refineDays, refineStart, refineParty,
                explicitInputParser.parseInterests(userInput));
        // HC-5：版本落库仍在轮内（用户可见一致性）；ETL 类副作用（会话知识切片
        // + 缓存失效广播）经 travel:chat:writeback 异步消费组执行（开关
        // perf.writeback-async.enabled，发布失败回退下方同步路径——双路径观察期）。
        boolean asyncDispatched = writebackAsyncEnabled && writebackEventPublisher != null
                && writebackEventPublisher.publishRefineWritten(sessionId, current.getId(), merged.content());
        if (!asyncDispatched) {
            sliceWriter.writeAfterGenerated(sessionId, current.getId(), merged.content());
            // HC-3-fix：缓存失效同步执行（HC-5 异步模式下由消费组执行）
            if (itineraryDetailCache != null) {
                itineraryDetailCache.evict(current.getId());
            }
        }
        log.info("[ItineraryWriteback] REFINE 回写完成: itineraryId={}, sessionId={}",
                current.getId(), sessionId);
        return Optional.of(current.getId());
    }

    private Optional<Long> createFromChat(Long userId, String sessionId, String userInput, String composedInput,
                                          String routePlanJson, String budgetJson,
                                          String clientRequestId,
                                          com.travel.common.config.ChatIntent intent) {
        // CY 追加轮（2026-12-15）：新建行程的目的地先看用户本轮原话（【当前问题】段），再看纯净化输入——
        // 偏好约束段可能带着锚定行程的城，而城市匹配并列时按清单顺序取胜，会把跨城新建的行程存成锚定城
        // （实弹：锚定青岛 + “再规划一个西安2日游” → 标题“青岛2日游”、内容却是西安）。本轮原话无城=回退既有口径。
        String destination = null;
        String currentQuestion = ExplicitInputParser.extractCurrentQuestion(composedInput);
        if (currentQuestion != null) {
            destination = explicitInputParser.parseDestinationWhitelist(currentQuestion);
        }
        // CN-B2b：dest 白名单主源（E-173 同族）——未命中回退 parseDestination 正则兜底
        if (destination == null || destination.isBlank()) {
            destination = explicitInputParser.parseDestinationWhitelist(userInput);
        }
        if (destination == null || destination.isBlank()) {
            destination = explicitInputParser.parseDestination(userInput);
        }
        // CN-B2a：days 权威源=生成内容 days 数组长度（E-173），>0 才覆盖用户输入正则面
        int routePlanDays = explicitInputParser.parseDaysFromRoutePlan(routePlanJson);
        Integer days = routePlanDays > 0 ? routePlanDays : explicitInputParser.parseDays(userInput);
        if (destination == null || days == null || days <= 0) {
            // CN-B2d（N4）：skip 日志分级——PLANNING 轮建版被跳=异常值得 WARN；
            // 其余（REFINE 跨城新建等）解析不到 dest/days 属常态 → DEBUG 降噪
            if (intent == com.travel.common.config.ChatIntent.PLANNING) {
                log.warn("[ItineraryWriteback] 无法从用户输入解析目的地/天数，跳过创建: sessionId={}",
                        sessionId);
            } else {
                log.debug("[ItineraryWriteback] 无法从用户输入解析目的地/天数，跳过创建: sessionId={}",
                        sessionId);
            }
            return Optional.empty();
        }
        Itinerary entity = new Itinerary();
        entity.setUserId(userId);
        entity.setDestination(destination);
        entity.setDays(days);
        entity.setBudget(explicitInputParser.parseBudget(userInput));
        // M28-12：首版建程解析兴趣（JSON 数组文本，与 /plan 表单路径同格式）
        List<String> interests = explicitInputParser.parseInterests(userInput);
        if (interests != null) {
            entity.setInterests(JsonUtils.toJson(interests));
        }
        // M28-9：同行人同确定性解析（"和家人去成都"→家庭；未提及 null）
        entity.setParty(explicitInputParser.parseParty(userInput));
        // M28-3：出发日期取 routePlan 首日（与 /plan 表单路径对齐，start_date 列不再恒空）
        entity.setStartDate(explicitInputParser.extractStartDate(routePlanJson));
        entity.setStatus(ItineraryStatus.GENERATED.name());
        entity.setTitle(destination + days + "日游");
        CostedContent content = mergeContent(null, routePlanJson, budgetJson);
        entity.setContent(content.content());
        entity.setMindmapData(buildMindmap(entity, content.content()));
        entity.setEstimatedCost(content.estimatedCost());
        // S-D0：桥传键优先（webflux 生成后可在超时后按此键查再决）；空则保持原生成语义
        entity.setClientRequestId(clientRequestId != null && !clientRequestId.isBlank()
                ? clientRequestId : "chat-" + UUID.randomUUID());
        entity.setSessionId(sessionId);
        persistenceService.insert(entity);
        if (versionService != null) {
            // M28-7：首版带约束快照（切换回 v1 时 budget/days/startDate 可恢复）
            versionService.recordFinalized(entity.getId(), entity.getContent(),
                    entity.getMindmapData(), entity.getEstimatedCost(),
                    entity.getDays(), entity.getBudget(), entity.getStartDate());
        }
        // 首次建版（v1）；版本服务缺失不影响主流程
        log.info("[ItineraryWriteback] 聊天规划已创建行程: itineraryId={}, destination={}, days={}",
                entity.getId(), destination, days);
        // Z-3a：首创建触发面统一——与 REFINE 分支同构（异步优先+发布失败同步回退；事件
        // type 仍为 REFINE，消费者零改）。双写者幂等前置核验通过（R214）：同步切片写
        // seq=itin:x:*、异步写 seq=itin:<id>:*，键空间不重叠且各自 delete-prefix 自幂等，
        // 检索面 F83 仅保留一套 itinerary_day 兜底混叠。
        boolean asyncDispatched = writebackAsyncEnabled && writebackEventPublisher != null
                && writebackEventPublisher.publishRefineWritten(sessionId, entity.getId(), entity.getContent());
        if (!asyncDispatched) {
            sliceWriter.writeAfterGenerated(sessionId, entity.getId(), entity.getContent());
            if (itineraryDetailCache != null) {
                itineraryDetailCache.evict(entity.getId());
            }
        }
        return Optional.of(entity.getId());
    }

    /**
     * M26-F1：REFINE 后同步约束列（确定性 parse；null=未提及不覆盖）。
     * 直接 UpdateWrapper 定向更新，避免与 updateCompleted 的全量更新耦合。
     * M28-3：出发日期来源 routePlan 首日日期（权威=LLM 本轮实际输出）。
     */
    private void applyRefinedConstraints(Itinerary current, String userInput, String routePlanJson) {
        applyRefinedConstraints(current, explicitInputParser.parseBudget(userInput),
                explicitInputParser.parseDays(userInput),
                explicitInputParser.extractStartDate(routePlanJson), explicitInputParser.parseParty(userInput),
                explicitInputParser.parseInterests(userInput));
    }

    /** M28-7：约束值由调用方解析传入（refine 复用同一份解析结果）。 */
    private void applyRefinedConstraints(Itinerary current,
            java.math.BigDecimal newBudget, Integer newDays, String newStart, String newParty) {
        applyRefinedConstraints(current, newBudget, newDays, newStart, newParty, null);
    }

    /** M28-12：增加 interests 约束列（与 budget/days/start/party 同款定向更新）。 */
    private void applyRefinedConstraints(Itinerary current,
            java.math.BigDecimal newBudget, Integer newDays, String newStart, String newParty,
            List<String> newInterests) {
        try {
            boolean partyChanged = newParty != null && !newParty.isBlank()
                    && !newParty.equals(current.getParty());
            boolean budgetChanged = newBudget != null
                    && (current.getBudget() == null || newBudget.compareTo(current.getBudget()) != 0);
            boolean daysChanged = newDays != null && newDays > 0
                    && !newDays.equals(current.getDays());
            boolean startChanged = newStart != null && !newStart.equals(current.getStartDate());
            String newInterestsJson = newInterests == null || newInterests.isEmpty()
                    ? null : JsonUtils.toJson(newInterests);
            boolean interestsChanged = newInterestsJson != null
                    && !newInterestsJson.equals(current.getInterests());
            if (!budgetChanged && !daysChanged && !startChanged && !partyChanged && !interestsChanged) {
                return;
            }
            com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Itinerary> uw =
                    new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Itinerary>()
                            .eq("id", current.getId());
            if (budgetChanged) {
                uw.set("budget", newBudget);
                current.setBudget(newBudget);
            }
            if (daysChanged) {
                uw.set("days", newDays);
                current.setDays(newDays);
            }
            if (startChanged) {
                uw.set("start_date", newStart);
                current.setStartDate(newStart);
            }
            if (partyChanged) {
                uw.set("party", newParty);
                current.setParty(newParty);
            }
            if (interestsChanged) {
                uw.set("interests", newInterestsJson);
                current.setInterests(newInterestsJson);
            }
            itineraryMapper.update(null, uw);
            log.info("[ItineraryWriteback] 约束列已更新: itineraryId={}, budget={}, days={}, startDate={}, party={}, interests={}",
                    current.getId(),
                    budgetChanged ? newBudget.toPlainString() : "(unchanged)",
                    daysChanged ? newDays : "(unchanged)",
                    startChanged ? newStart : "(unchanged)",
                    partyChanged ? newParty : "(unchanged)",
                    interestsChanged ? newInterestsJson : "(unchanged)");
        } catch (Exception e) {
            log.warn("[ItineraryWriteback] 约束列更新失败（不阻断回写）: id={}, error={}",
                    current.getId(), e.getMessage());
        }
    }

    /** 用确定性 MindmapGenerator 根据最新 content 生成思维导图；失败保留原值/null。 */
    private String buildMindmap(Itinerary holder, String contentJson) {
        if (holder == null || contentJson == null || contentJson.isBlank()) {
            return null;
        }
        try {
            ItineraryResponseDTO.MindmapData mindmap = mindmapGenerator.generate(
                    holder.getTitle() == null || holder.getTitle().isBlank()
                            ? holder.getDestination() + holder.getDays() + "日游"
                            : holder.getTitle(),
                    holder.getDestination(),
                    holder.getDays(),
                    holder.getBudget() != null ? holder.getBudget().toPlainString() : null,
                    contentJson);
            return mindmap == null ? null : JsonUtils.toJson(mindmap);
        } catch (Exception e) {
            log.warn("[ItineraryWriteback] 思维导图生成失败（保留 null）: itineraryId={}, error={}",
                    holder.getId(), e.getMessage());
            return null;
        }
    }

    private Itinerary findLatestBySession(String sessionId) {
        return findLatestBySession(sessionId, null);
    }

    /** CN-B3d：REFINE 有效目标门端口1实实现——按 session_id 查行程 id 列表。 */
    @Override
    public java.util.List<Long> findSessionItineraryIds(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return java.util.List.of();
        }
        return itineraryMapper.selectList(new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<Itinerary>()
                        .eq("session_id", sessionId).select("id"))
                .stream().map(Itinerary::getId).toList();
    }

    /**
     * M23（P-D/E2）：单锚定时 REFINE 目标=锚定行程（确定性，替代隐式"最近更新"）；
     * 锚定行程仍要求归属本人（selectById 校验在调用方 syncAfterPlanning 语义内）。
     * 多锚定/无锚定回退原"最近更新"语义。
     * CN-B3e：回退目标收紧——最终目标必须 ∈ findSessionItineraryIds(sessionId)；
     * 会话集查询**异常=fail-open 维持原候选+WARN**（与 B3d 对齐，防 knowledge 抖动
     * 掐断合法 REFINE 写回路径）；仅**成功返回空集**时才收紧为无目标（null）。
     */
    private Itinerary findLatestBySession(String sessionId, List<Long> anchorIds) {
        Itinerary candidate = resolveLatestCandidate(sessionId, anchorIds);
        if (candidate == null) {
            return null;
        }
        try {
            java.util.List<Long> sessionIds = findSessionItineraryIds(sessionId);
            if (!sessionIds.contains(candidate.getId())) {
                log.warn("[ItineraryWriteback] REFINE 回退目标越界收紧: sessionId={}, candidateId={}",
                        sessionId, candidate.getId());
                return null;
            }
        } catch (Exception e) {
            log.warn("[ItineraryWriteback] 会话行程集查询异常，回退目标维持旧行为（fail-open）: sessionId={}",
                    sessionId);
        }
        return candidate;
    }

    /** CN-B3e：候选解析（原单锚定+最近更新两分支原样抽取，语义零变化）。 */
    private Itinerary resolveLatestCandidate(String sessionId, List<Long> anchorIds) {
        if (anchorIds != null && anchorIds.size() == 1) {
            Itinerary anchored = itineraryMapper.selectById(anchorIds.get(0));
            if (anchored != null) {
                return anchored;
            }
        }
        return itineraryMapper.selectOne(new QueryWrapper<Itinerary>()
                .eq("session_id", sessionId)
                .orderByDesc("updated_at")
                .last("LIMIT 1"));
    }

    private static boolean validRoutePlan(String routePlanJson) {
        try {
            Map<?, ?> root = JsonUtils.fromJson(routePlanJson, Map.class);
            Object days = root == null ? null : root.get("days");
            return days instanceof List<?> list && !list.isEmpty();
        } catch (Exception e) {
            return false;
        }
    }

    /** 终态 content + 估算费用（routePlan/budgetEstimate 合并）。 */
    record CostedContent(String content, java.math.BigDecimal estimatedCost) {
    }

    public static CostedContent mergeContent(String currentContent, String routePlanJson,
                                      String budgetJson) {
        Map<String, Object> root = new java.util.LinkedHashMap<>();
        if (currentContent != null && !currentContent.isBlank()) {
            try {
                Map<?, ?> parsed = JsonUtils.fromJson(currentContent, Map.class);
                if (parsed != null) {
                    parsed.forEach((k, v) -> root.put(String.valueOf(k), v));
                }
            } catch (Exception ignored) {
                // 旧 content 损坏时以空根重建（仅保留新 routePlan）
            }
        }
        try {
            Object routePlan = JsonUtils.fromJson(routePlanJson, Map.class);
            root.put("routePlan", routePlan);
        } catch (Exception e) {
            String fallbackContent = currentContent == null || currentContent.isBlank()
                    ? "{\"routePlan\":" + routePlanJson + "}"
                    : currentContent;
            return new CostedContent(fallbackContent, null);
        }
        // CX 实弹修正（2026-12-07）：预算段不可解析（预算子代理失败时的异常文本/降级占位）只丢预算段、
        // 保留既有预算估算。原实现与路线段同一个 try——预算解析失败会让整次合并退回旧内容，REFINE 的新路线
        // 被静默丢弃：聊天回答已是新路线、行程库仍是旧路线，日志还记"REFINE 回写完成"。
        if (budgetJson != null && !budgetJson.isBlank()) {
            try {
                Object budget = JsonUtils.fromJson(
                        com.travel.common.util.AgentOutputUtils.stripCodeFence(budgetJson), Map.class);
                if (budget != null) {
                    root.put("budgetEstimate", budget);
                }
            } catch (Exception budgetFailure) {
                log.warn("[ItineraryWriteback] budgetEstimate 不可解析，保留原预算估算: length={}", budgetJson.length());
            }
        }
        return new CostedContent(JsonUtils.toJson(root),
                estimatedCostFrom(root.get("budgetEstimate")));
    }

    @SuppressWarnings("unchecked")
    private static java.math.BigDecimal estimatedCostFrom(Object budgetEstimate) {
        if (!(budgetEstimate instanceof Map<?, ?> map)) {
            return null;
        }
        Object total = map.get("totalCost");
        if (total == null) {
            return null;
        }
        try {
            return new java.math.BigDecimal(total.toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // CI-D6：extractExplicitInput/parseInterests 静态 shim 退役——测试引用迁 writeback/ExplicitInputParser 真宿主。

    /** CH-A3：party 规范值解析实例委托（ChatWordLists yml 单源；原静态 shim 零消费退役）。 */
    public String parseParty(String input) {
        return explicitInputParser.parseParty(input);
    }

    public Integer parseDays(String input) {
        return explicitInputParser.parseDays(input);
    }

    public String parseDestination(String input) {
        return explicitInputParser.parseDestination(input);
    }

    public BigDecimal parseBudget(String input) {
        return explicitInputParser.parseBudget(input);
    }

}
