package com.travel.knowledge.rag.service;

import com.travel.common.util.JsonUtils;
import com.travel.knowledge.rag.model.QueryIntent;
import com.travel.knowledge.rag.config.QueryUnderstandingProperties;
import com.agentic.framework.rag.support.metrics.RagRoutingMetrics;
import com.travel.common.trace.SpanCollector;
import org.springframework.beans.factory.annotation.Autowired;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import com.agentic.framework.core.exec.AgenticExecutors;
import com.agentic.framework.rag.support.misc.RagJsonExtractor;

/**
 * 查询理解服务（F40/P1）。
 *
 * <p>前置理解层：LLM 将自由文本查询抽取为结构化 {@link QueryIntent}；
 * LLM 失败/输出非法时回退本地启发式（城市/类型/免费关键词检测），保证链路可用。</p>
 */
@Slf4j
@Service
public class QueryUnderstandingServiceImpl implements QueryUnderstandingService {

    private final ChatModel chatModel;
    private final QueryUnderstandingProperties properties;
    /** 意图 LRU 缓存（access-order，容量由配置 cacheSize 控制） */
    /** CN-F10：LruTtlCache 组合（TTL=Long.MAX_VALUE=纯容量 LRU 语义等价；容量=构造时 cacheSize）。 */
    private final com.agentic.framework.core.util.LruTtlCache<String, QueryIntent> cache;

    /** S-B5b：Span 采集挂点（optional 注入，缺省自给=未绑定时挂点空安全跳过） */
    private SpanCollector spanCollector = new SpanCollector();

    @Autowired(required = false)
    void setSpanCollector(SpanCollector spanCollector) {
        this.spanCollector = spanCollector;
    }

    /** AJ-1b：QU 缓存命中观测挂点（optional 注入，缺省 null=未绑定时跳过，S-B5b 同款；常开无键） */
    private RagRoutingMetrics ragMetrics;

    /** CV-G3：城市目录 robust 面（optional 注入；enabled=false=旧 detectCity 逐字） */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.travel.common.geo.CityCatalog cityCatalogRobust;

    /** CW-E3（#130）：POI 归属城市索引（optional；null/空=旧行为=丢弃信号） */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.travel.knowledge.rag.support.PoiCityIndex poiCityIndex;

    /** CV-G3：通用词碰撞黑名单追加项（travel.geo.city-match-blocklist；单源在 classpath 资源，见 CityNames.blocklist()） */
    @org.springframework.beans.factory.annotation.Value("${travel.geo.city-match-blocklist:}")
    private java.util.List<String> cityMatchBlocklistRaw;

    /** CV-G3：黑名单集（initCityRobustFace 归一；= classpath 单源资源 ∪ yml/Nacos 追加项） */
    private java.util.Set<String> cityMatchBlocklist = java.util.Set.of();

    /** CV-G3：健壮面初始化——①catalog initMatchKeys ②单字别名键启动期拒绝（fail-fast，
     *  列出键计数不列原文）③黑名单键归一（逗号串→set，并入 classpath 单源资源） */
    @jakarta.annotation.PostConstruct
    void initCityRobustFace() {
        if (cityCatalogRobust != null && cityCatalogRobust.isEnabled()) {
            cityCatalogRobust.initMatchKeys();
        }
        java.util.Set<String> singles = new java.util.HashSet<>();
        for (String k : properties.cityAliasMap().keySet()) {
            if (k.length() == 1) {
                singles.add(k);
            }
        }
        if (!singles.isEmpty()) {
            throw new IllegalStateException(
                    "city-aliases 单字别名键 " + singles.size() + " 个=contains 碰撞面，启动期拒绝");
        }
        // CX-F7b：有效集 = classpath 单源资源 ∪ yml/Nacos 追加项（原仅此一处消费的 Nacos 键降为追加项）
        java.util.Set<String> effectiveBlocklist = new java.util.HashSet<>(cityMatchBlocklistRaw == null
                ? java.util.List.of() : cityMatchBlocklistRaw);
        effectiveBlocklist.addAll(com.travel.common.util.CityNames.blocklist());
        cityMatchBlocklist = effectiveBlocklist;
    }

    @Autowired(required = false)
    void setRagMetrics(RagRoutingMetrics ragMetrics) {
        this.ragMetrics = ragMetrics;
    }

    /** AN-1b：QU LLM 专用执行器（虚拟线程 per-task=方案修正 1②；无界无拒绝面，信号量为唯一并发闸） */
    private static final ExecutorService QU_LLM_EXECUTOR = AgenticExecutors.createVirtual("rag-queryunderstanding-llm");

    /** AN-1a：QU LLM 并发帽信号量（懒建随 maxConcurrentLlm 配置值；0=不限不建不闸） */
    private Semaphore quLlmSlots;
    private int quLlmSlotsCap;

    /** AN-1a：信号量懒建访问器（容量随配置值；0=返回 null=不闸，E-33 现状语义；包级=测试同包直取观测面） */
    Semaphore quLlmSlots() {
        int cap = properties.getMaxConcurrentLlm();
        if (cap <= 0) {
            return null;
        }
        synchronized (this) {
            if (quLlmSlots == null || quLlmSlotsCap != cap) {
                quLlmSlots = new Semaphore(cap);
                quLlmSlotsCap = cap;
            }
            return quLlmSlots;
        }
    }

    // M7 Batch 4：高频短输出 → light 角色（注册表默认 qwen-flash；RAG 评测硬门禁守护质量）
    public QueryUnderstandingServiceImpl(@Qualifier("lightModel") ChatModel chatModel,
                                     QueryUnderstandingProperties properties) {
        this.chatModel = chatModel;
        this.properties = properties;
        this.cache = new com.agentic.framework.core.util.LruTtlCache<>(
            Math.max(1, properties.getCacheSize()), Long.MAX_VALUE / 4); // CN-F10：近永不过期（MAX 溢出面规避）
    }

    /**
     * 查询理解入口：优先 LLM 抽取（可配置开关），失败回退启发式；结果 LRU 缓存
     */
    /** CJ-E4：围栏开关（@Value 默认 false=字节等值；包级 setter=单测直设面）。 */
    @org.springframework.beans.factory.annotation.Value("${travel.guard.user-fence.enabled:true}")
    private boolean userFenceEnabled;

    /** 开关覆盖面（包级=单测直设）。 */
    void setUserFenceEnabled(boolean enabled) {
        this.userFenceEnabled = enabled;
    }

    public QueryIntent understand(String query) {
        String q = query == null ? "" : query.trim();
        QueryIntent cached = cache.get(q);
        if (cached != null) {
            if (ragMetrics != null) {
                ragMetrics.recordQuCacheHit();
            }
            return cached;
        }
        if (ragMetrics != null) {
            ragMetrics.recordQuCacheMiss();
        }
        // S-B5b：查询理解段 span（同线程上下文，未绑定空安全跳过）
        SpanCollector.Span quSpan = spanCollector.start("qu", "understanding");
        QueryIntent result;
        boolean acquired = false;
        try {
            if (properties.isEnabled()) {
                // AN-1a 并发信号量：tryAcquire 失败=fail-open（原始查询走启发式继续检索+计数）——不排队不加延迟
                Semaphore slots = quLlmSlots();
                if (slots != null) {
                    if (!slots.tryAcquire()) {
                        if (ragMetrics != null) {
                            ragMetrics.recordQuOverflow();
                        }
                        log.info("[QueryUnderstanding] QU 并发帽({})已满，fail-open 启发式兜底", properties.getMaxConcurrentLlm());
                        return failOpen(q, quSpan, "overflow");
                    }
                    acquired = true;
                }
                // AN-1b 调用超时：限时 get——超时=cancel(true)+fail-open+计数（虚拟线程阻塞 get 零载体代价）；0=不限现状直调
                if (properties.getLlmTimeoutMs() > 0) {
                    // FutureTask 而非 CompletableFuture：cancel(true) 必须真实打断底层调用线程（skill 四硬规则语义本体）
                    FutureTask<QueryIntent> future = new FutureTask<>(() -> extractByLlm(q));
                    QU_LLM_EXECUTOR.execute(future);
                    try {
                        QueryIntent llm = future.get(properties.getLlmTimeoutMs(), TimeUnit.MILLISECONDS);
                        result = llm != null ? llm : heuristic(q);
                    } catch (TimeoutException te) {
                        future.cancel(true); // 超时路径必须 cancel(true)（skill 四硬规则=P0⑲）
                        if (ragMetrics != null) {
                            ragMetrics.recordQuTimeout();
                        }
                        log.info("[QueryUnderstanding] LLM 抽取超时({}ms)，fail-open 启发式兜底", properties.getLlmTimeoutMs());
                        return failOpen(q, quSpan, "timeout");
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        future.cancel(true);
                        if (ragMetrics != null) {
                            ragMetrics.recordQuTimeout();
                        }
                        log.info("[QueryUnderstanding] LLM 抽取等待被中断，fail-open 启发式兜底");
                        return failOpen(q, quSpan, "interrupted");
                    } catch (ExecutionException ee) {
                        // extractByLlm 自带 catch→null 永不抛；载体面兜底按原异常语义外抛（方案 §2.1）
                        Throwable cause = ee.getCause() != null ? ee.getCause() : ee;
                        if (cause instanceof RuntimeException re) {
                            throw re;
                        }
                        throw new IllegalStateException(cause);
                    }
                } else {
                    QueryIntent llm = extractByLlm(q);
                    result = llm != null ? llm : heuristic(q);
                }
                log.info("[QueryUnderstanding] LLM 抽取: {}", result);
            } else {
                result = heuristic(q);
                log.info("[QueryUnderstanding] LLM 已禁用，使用启发式: {}", result);
            }
        } finally {
            if (acquired) {
                Semaphore slots = quLlmSlots();
                if (slots != null) {
                    slots.release();
                }
            }
        }
        if (quSpan != null) {
            Map<String, Object> quAttrs = new LinkedHashMap<>();
            quAttrs.put("llmEnabled", properties.isEnabled());
            quAttrs.put("city", result.city());
            quAttrs.put("type", result.type());
            quAttrs.put("keywords", result.keywords() == null ? 0 : result.keywords().size());
            spanCollector.end(quSpan, "ok", quAttrs);
        }
        if (properties.getCacheSize() > 0) {
            int before = cache.size();
            cache.put(q, result);
            // CN-F10：驱逐观测面保留（put 后 size 未增=发生驱逐，quCacheEvict 计数对齐）
            if (cache.size() == before && ragMetrics != null) {
                ragMetrics.recordQuCacheEvict();
            }
        }
        return result;
    }

    /**
     * AN-1 fail-open 统一出口：end span（观测面收口，防楔死期 span 泄漏）+返回启发式兜底。
     * 调用方以早退跳过 cache.put——瞬态降级不得被 LRU 固化（方案修正 1④）；
     * 配置态 heuristic 可缓存=既有语义，两态区分。
     */
    private QueryIntent failOpen(String q, SpanCollector.Span quSpan, String reason) {
        QueryIntent fallback = heuristic(q);
        if (quSpan != null) {
            Map<String, Object> attrs = new LinkedHashMap<>();
            attrs.put("llmEnabled", properties.isEnabled());
            attrs.put("failOpen", reason);
            attrs.put("city", fallback.city());
            attrs.put("type", fallback.type());
            attrs.put("keywords", fallback.keywords() == null ? 0 : fallback.keywords().size());
            spanCollector.end(quSpan, "ok", attrs);
        }
        return fallback;
    }

    /**
     * LLM 结构化抽取；返回 null 表示失败（走启发式兜底）
     */
    private QueryIntent extractByLlm(String query) {
        try {
            // M18-2：prompt 外置 prompts/query_understanding.st（H13）
            // CJ-E4：用户段围栏（默认关；true=系统句+定界——llm-expand 输出可能变化→检索面变化
            // 已声明，翻转=审计段 golden 容差双跑后）
            String fencedQuery = userFenceEnabled?
                    com.agentic.framework.core.content.UserFence.SYSTEM_HINT + com.agentic.framework.core.content.UserFence.fence(query)
                    : query;
            // CY-E3 op a4：type 枚举面单源=TypeTaxonomy（type-keywords 覆盖块已删）；
            // 第 6/7 两行占位符同一来源传两次（不引入第二份词表）
            String typeEnum = String.join("/", com.travel.common.geo.TypeTaxonomy.loadDefault().typeKeywords().keySet());
            String prompt = com.travel.common.util.PromptFiles.get("query_understanding")
                    .formatted(fencedQuery, typeEnum, typeEnum);
            String response = chatModel.call(prompt);
            String json = extractJson(response);
            if (json == null) {
                return null;
            }
            IntentRaw raw = JsonUtils.fromJson(json, IntentRaw.class);
            if (raw == null) {
                return null;
            }
            return new QueryIntent(
                    normalizeCity(raw.city()),
                    validateLlmType(raw.type(), query),
                    normalizeKeywords(raw.keywords(), query),
                    Boolean.TRUE.equals(raw.freeOnly()),
                    query);
        } catch (Exception e) {
            log.warn("[QueryUnderstanding] LLM 抽取失败: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 启发式兜底（不依赖 LLM）
     */
    private QueryIntent heuristic(String query) {
        return new QueryIntent(
                detectCity(query),
                detectType(query),
                List.of(),
                containsAny(query, properties.getFreeTicketKeywords().toArray(new String[0])),
                query);
    }

    /**
     * CN-G1：cities 长名优先——扫描改最长命中（复审修正：只改代码侧匹配算法，
     * 不动 cities 列表数据与 Nacos——"张家界天门山"→张家界而非天门）。
     * 单字城零影响（"去北京"→北京 语义不变）。
     */
    private String detectCity(String query) {
        // CN-G2a：别名映射优先（最长键优先——"大理州"3 字长于"大理"2 字等嵌套面；
        // 命中别名→规范城直返，未命中别名→cities 原链）
        // CN-G2b 联带修复（G2a 潜缺陷披露）：单字别名键（canonical 27 实存 京/沪/穗/蓉/渝/津）
        // contains 碰撞面——"南京三日游"含"京"键→别名恒胜误返"北京"。改别名∪清单城并集最长
        // 匹配+同长城名优先（G2b chat 两面同款三面一致）；G2a 锁定面语义不变（长别名如
        // 香格里拉4 字/延吉2 字仍胜直返映射，城名直命中路径同值）。
        // CV-G3：robust 开关开=CityCatalog.resolve 健壮面单源（归一前置/单字别名禁用/
        // 块名单/POI 抑制钩子）；开关关=既有 G2b 并集最长匹配逐字保留
        if (cityCatalogRobust != null && cityCatalogRobust.isEnabled()) {
            // CW-E3（#130）：第二参传 POI 归属城市索引（命中更长 POI 名且归属唯一时改判归属城市）
            return cityCatalogRobust.resolve(query,
                    com.travel.common.geo.CityCatalog.ResolveOptions.of(
                            cityMatchBlocklist, null, properties.cityAliasMap(),
                            poiCityIndex == null ? java.util.Map.of() : poiCityIndex.get()));
        }
        String aliasBest = null;
        for (java.util.Map.Entry<String, String> e : properties.cityAliasMap().entrySet()) {
            if (query.contains(e.getKey())
                    && (aliasBest == null || e.getKey().length() > aliasBest.length())) {
                aliasBest = e.getKey();
            }
        }
        String best = null;
        for (String city : properties.getCities()) {
            if (query.contains(city)
                    && (best == null || city.length() > best.length())) {
                best = city;
            }
        }
        if (best != null && (aliasBest == null || best.length() >= aliasBest.length())) {
            return best;
        }
        if (aliasBest != null) {
            return properties.cityAliasMap().get(aliasBest);
        }
        return null;
    }

    private String detectType(String query) {
        String matched = null;
        for (Map.Entry<String, List<String>> entry : properties.getTypeKeywords().entrySet()) {
            if (containsAnyType(query, entry.getValue().toArray(new String[0]))) {
                if (matched != null) {
                    // F74：多类型并存（如 美食+购物）→ 不按单一类型过滤，交给 BM25/KNN 语义匹配
                    return null;
                }
                matched = entry.getKey();
            }
        }
        return matched;
    }

    private boolean containsAny(String text, String... tokens) {
        for (String t : tokens) {
            if (text.contains(t)) {
                return true;
            }
        }
        return false;
    }

    /**
     * AA-3（记录项清偿·授权行为修正）：type 命中放宽——复合关键词拆词元任一命中。
     *
     * <p>词元=≥3 字词的头/尾 2 字连续子串（如「美食街」→美食+食街、「文化景点」→文化+景点）。
     * 等价性：全词在场=原 contains 语义原样（单关键词行为零变）；仅放宽复合词被间隔/
     * 变体拆开的过紧场景（如「美食 街区」未含整串「美食街」）。freeOnly 免费语义
     * 不走本方法（保持严格 contains，防「花钱」类误判）。</p>
     */
    private boolean containsAnyType(String text, String... tokens) {
        for (String t : tokens) {
            if (t == null || t.isEmpty()) {
                continue;
            }
            if (text.contains(t)) {
                return true;
            }
            if (t.length() >= 3
                    && (text.contains(t.substring(0, 2)) || text.contains(t.substring(t.length() - 2)))) {
                return true;
            }
        }
        return false;
    }

    /** CK-D3（G-30）：市/自治区/自治州/地区/盟/林区 后缀归一——LLM 返"济南市"时
     *  termQuery 字面不等=0 召回（前端有去"市"防御后端无）。二段式：先 contains 命中
     *  直返；未命中→剥后缀再 contains；仍无→原值（最长相邻后缀优先=自治州先于州族）。 */
    String normalizeCity(String city) { // CL-C9：包级可见=单测直连（先例同款）
        if (city == null || city.isBlank() || "null".equalsIgnoreCase(city) || "无".equals(city)) {
            return null;
        }
        String trimmed = city.trim();
        // CL-C9：别名单源链——命中别名→映射→继续原链（后缀剥离→cities 校验）
        java.util.Map<String, String> aliases = properties.cityAliasMap();
        if (aliases != null && aliases.containsKey(trimmed)) {
            trimmed = aliases.get(trimmed);
        }
        // CV 审计（G2 开关评估实弹抓出）：省名不是城市过滤值——LLM 抽取对"海南三日游"返 city=海南，
        // 过滤条件 city=海南 在库内零召回（景点存地级市名）。目录开启且为"仅省名"（省级短名/全称，
        // 直辖市不算）→ 直返 null=不加城市过滤，交给语义检索。目录关闭=旧行为逐字。
        if (cityCatalogRobust != null && cityCatalogRobust.isProvinceOnly(trimmed)) {
            return null;
        }
        // 段一：全名 equals 清单命中=归一态——但清单另有以 trimmed 为前缀的更长全称条目时
        // （"延边"+"延边朝鲜族自治州"并存），trimmed 可能是带后缀形态，须先进段二剥
        if (hitsUniverse(trimmed) && prefixOfUniverse(trimmed) == null) {
            return trimmed;
        }
        // 段二：剥后缀再试（后缀清单按长度降序=最长相邻优先；循环剥≤3 轮=多级
        // 行政后缀如"朝鲜族自治州"两段；每轮 equals 校验，不再变化即止）
        String cur = trimmed;
        for (int round = 0; round < 3; round++) {
            boolean strippedAny = false;
            for (String suffix : suffixes()) {
                // CX-F7a：CityNames 同款 ≥2 字余量规则（原 >suffix.length=1 字余量也剥）
                if (cur.endsWith(suffix) && cur.length() - suffix.length() >= 2) {
                    String stripped = cur.substring(0, cur.length() - suffix.length());
                    if (hitsUniverse(stripped)) {
                        return stripped;
                    }
                    // CK-D3：剥后仍不命中→清单项前缀校验（"延边朝鲜"startsWith"延边"→返清单项）
                    String prefixHit = prefixOfUniverse(stripped);
                    if (prefixHit != null) {
                        return prefixHit;
                    }
                    cur = stripped;
                    strippedAny = true;
                    break;
                }
            }
            if (!strippedAny) {
                break;
            }
        }
        return trimmed;
    }

    /** CK-D3：清单项前缀校验（剥后残余以清单项开头→返回该清单项；多级后缀面）。 */
    private String prefixOfUniverse(String name) {
        var cities = properties.getCities();
        if (cities == null || cities.isEmpty()) {
            return null;
        }
        for (String c : cities) {
            if (name.startsWith(c)) {
                return c;
            }
        }
        return null;
    }

    /** CK-D3：清单命中（equals 字面=termQuery 命中判据；段一归一态直返/段二剥离后校验共用）。 */
    private boolean hitsUniverse(String name) {
        var cities = properties.getCities();
        if (cities == null || cities.isEmpty()) {
            return false;
        }
        for (String c : cities) {
            if (name.equals(c)) {
                return true;
            }
        }
        return false;
    }

    /** CW-E2：后缀清单单入口迁移 GeoProperties（travel.geo.city-suffixes，长在前）；yml 键退役。 */
    private java.util.List<String> suffixes() {
        return com.travel.common.util.CityNames.suffixes();
    }

    private String normalizeType(String type) {
        if (type == null || type.isBlank() || "null".equalsIgnoreCase(type) || "无".equals(type)) {
            return null;
        }
        String t = type.trim().toUpperCase();
        // CL-C10：六型 regex 硬编码→typeKeywords.keySet()（词表可扩展唯一阻断点修复——
        // yml 声明 HOTEL/TRANSPORT 后本分支自动放行；CI 批"零语料封印"裁决背景：
        // 扩型后 QU 产出空结果集=诚实降级行为面，javadoc 披露在案）
        if (properties.getTypeKeywords().containsKey(t)) {
            return t;
        }
        return null;
    }

    /**
     * M7-8：LLM 抽取的 type 必须被原始查询中的类型词支撑，否则置 null。
     *
     * <p>背景：qwen-turbo 曾把“帮我规划重庆一日游”抽成 type=FOOD/keywords=[重庆, 美食]，
     * 该幻觉会进入 RagFilterBuilder 的 type 过滤，导致本可命中的城市景点检索为空。
     * 校验通过配置 typeKeywords + 同义词表判定；查询明确表达类型时不受影响。</p>
     */
    private String validateLlmType(String type, String query) {
        String t = normalizeType(type);
        if (t == null || query == null || query.isBlank()) {
            return t;
        }
        List<String> triggers = new ArrayList<>(
                properties.getTypeKeywords().getOrDefault(t, List.of()));
        // M8-2：同义词表并入配置单源（默认值与迁移前逐字一致，行为等价）
        triggers.addAll(properties.getTypeSynonyms().getOrDefault(t, List.of()));
        if (!containsAnyType(query, triggers.toArray(new String[0]))) {
            log.debug("[QueryUnderstanding] LLM 推断 type={} 但原始查询无对应关键词，置为 null: query={}",
                    t, query);
            return null;
        }
        // M8-7：查询同时表达多个类型（如“文化+美食”“美食和购物”）→ 置 null。
        // 背景：真实冒烟中“帮我规划成都3日游，预算3000元，喜欢文化和美食”被 LLM 抽成
        // 单一 CULTURE，type 过滤后成都候选仅剩 1 条，下游路线只能靠模型自身知识补景点
        // （武侯祠/杜甫草堂等不在候选集）。heuristic 路径已有多类型置 null 规则，
        // LLM 路径补上同一确定性规则（prompt 虽要求 LLM 输出 null，但校验不能依赖 LLM 自觉）。
        int matchedTypes = 0;
        for (String typeKey : properties.getTypeKeywords().keySet()) {
            List<String> words = new ArrayList<>(
                    properties.getTypeKeywords().getOrDefault(typeKey, List.of()));
            words.addAll(properties.getTypeSynonyms().getOrDefault(typeKey, List.of()));
            if (containsAnyType(query, words.toArray(new String[0]))) {
                matchedTypes++;
            }
        }
        if (matchedTypes > 1) {
            log.debug("[QueryUnderstanding] 查询命中 {} 个类型类别，LLM 单类型 {} 置为 null: query={}",
                    matchedTypes, t, query);
            return null;
        }
        return t;
    }

    /**
     * M7-8：关键词清洗——只保留“能在原始查询文本中找到”的词，并去重。
     *
     * <p>背景：qwen-turbo 曾把“帮我规划重庆一日游”抽成 keywords=[重庆, 美食]，
     * type 已由 {@link #validateLlmType} 置 null，但 keywords 中幻觉词仍会污染
     * 日志与后续可能的关键词检索；此处按原文锚定过滤，保证意图数据干净。</p>
     */
    private List<String> normalizeKeywords(List<String> keywords, String query) {
        if (keywords == null) {
            return List.of();
        }
        String q = query == null ? "" : query.trim();
        return keywords.stream()
                .filter(k -> k != null && !k.isBlank())
                .map(String::trim)
                .filter(k -> !q.isEmpty() && q.contains(k))
                .distinct()
                .toList();
    }

    /**
     * 从 LLM 响应中提取 JSON（容忍 ```json 代码块与前后噪声）
     */
    private String extractJson(String response) {
        return RagJsonExtractor.extractObject(response);
    }

    /** LLM JSON 反序列化中间对象 */
    private record IntentRaw(String city, String type, List<String> keywords, Boolean freeOnly) {
    }
}
