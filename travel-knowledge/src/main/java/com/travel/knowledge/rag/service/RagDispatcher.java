package com.travel.knowledge.rag.service;
import com.travel.common.exception.ErrorCode;
import com.travel.common.exception.BusinessException;

import com.travel.common.util.JsonUtils;
import com.travel.knowledge.rag.support.QueryCacheKeys;
import com.travel.knowledge.rag.config.TravelConfigKeys;
import com.travel.knowledge.rag.config.RagRouteProperties;
import com.agentic.framework.rag.core.GatePolicy;
import com.travel.knowledge.rag.model.QueryIntent;
import com.travel.knowledge.rag.model.RetrievedSearchDoc;
import com.travel.knowledge.rag.model.SearchResult;
import com.travel.knowledge.rag.router.AutoRagRouterAgent;
import com.travel.knowledge.rag.router.RagSupervisorAgent;
import com.agentic.framework.rag.strategy.RagStrategyPort;
import com.agentic.framework.rag.support.misc.HedgeInFlightRegistry;
import com.agentic.framework.rag.core.RetrievedDoc;
import com.agentic.framework.rag.support.cache.QueryCoalescer;
import com.agentic.framework.rag.support.cache.QueryTtlCache;
import com.agentic.framework.rag.support.metrics.RagRoutingMetrics;
import com.travel.common.trace.SpanCollector;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import com.agentic.framework.core.exec.AgenticExecutors;
import com.agentic.framework.core.exec.LlmCallRunner;

/**
 * RAG 策略调度器
 *
 * <p>通过 ragType 参数路由到对应的 RAG 策略实现。</p>
 *
 * <p>4 种策略：</p>
 * <ul>
 *   <li>naive: 单路 BM25（NaiveRagStrategy）</li>
 *   <li>hybrid: BM25+KNN+RRF 混合检索（HybridRagStrategy，默认）</li>
 *   <li>self_rag: 自适应检索（SelfRagStrategy）</li>
 *   <li>corrective_rag: 查询重写（CorrectiveRagStrategy）</li>
 * </ul>
 *
 * <p>借鉴开源 Travel-Agent 的 RAGDispatcher 思想。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@Component
public class RagDispatcher {

    private final Map<String, RagStrategyPort> strategies;
    private final AutoRagRouterAgent autoRagRouterAgent;
    private final RagSupervisorAgent ragSupervisorAgent;
    private final RagRoutingMetrics metrics;
    private final QueryTtlCache<RetrievedSearchDoc> queryTtlCache;
    /** BG-6（E-72 两步法）：Spring 原生 Map 注入（key=beanName）后按 SPI name()（=segment()）re-key 的业务索引——按段编排的收集点位 */
    /** BG-6（E-72 两步法）：Spring 原生 Map 注入（key=beanName）后按 GatePolicy.name() re-key 的业务索引——禁直接用 beanName 做业务键 */
    private final Map<String, GatePolicy> gatePoliciesByName;

    @Value("${travel.rag.default-type:hybrid}")
    private String defaultType;

    /** BV-6：auto heuristic decider (business vocabulary injected; framework stays neutral). */
    private final com.agentic.framework.rag.route.RagRouteDecider routeDecider;

    /** P3：auto 复杂查询首选路由（supervisor / agent / heuristic），A/B 用——
     * E-148（CH-A4）：码内默认 supervisor 已删（CF-C4 起 Nacos 真值=agent），缺键=placeholder
     * 解析失败拒启（L359 的 null 防御保留为防御面）。 */
    /** CK-C4：auto-router 热更面——@Value 字段退役，读 RouteProperties.autoRouterMode
     *  （逐调用读=Nacos 改值即时生效；缺省 "supervisor"=原 @Value 缺省语义）。 */
    private com.travel.knowledge.rag.config.RagRouteProperties routeProperties;

    private String autoRouterMode() {
        return routeProperties == null ? "supervisor" : routeProperties.getAutoRouterMode();
    }

    /** S-B2b（L1c）：对冲单飞注册表（optional 注入，bean 缺省=预启关闭，构造签名零变更——MR-D2 先例；BN-1 定界实例=RetrievedSearchDoc） */
    private HedgeInFlightRegistry<RetrievedSearchDoc> hedgeRegistry;

    /** CW-G1b：hedge 键统一——与 HybridRagStrategy 共用 travel.rag.hedge-enabled（默认 false=回退态） */
    @org.springframework.beans.factory.annotation.Value("${travel.rag.hedge-enabled:false}")
    private boolean hedgeEnabled;

    void setHedgeEnabled(boolean hedgeEnabled) {
        this.hedgeEnabled = hedgeEnabled;
    }

    /** S-B2b：预启专用虚拟线程池（F46：与两 router 同 idiom，每类自有池，不共用公共 ForkJoinPool） */
    private static final ExecutorService HEDGE_EXECUTOR = AgenticExecutors.createVirtual("knowledge-ragdispatcher-hedge");

    /** S-B2b：预启预算（P0⑫ 红线 <10s；对齐 supervisor 执行层 8s） */
    private static final long HEDGE_BUDGET_SECONDS = 8;

    /** S-B2b：optional 注入对冲协作件（B-1 注册表 bean） */
    @Autowired(required = false)
    void setHedgeRegistry(HedgeInFlightRegistry<RetrievedSearchDoc> hedgeRegistry) {
        this.hedgeRegistry = hedgeRegistry;
    }

    /** S-B5a：Span 采集（optional 注入，缺省自给实例=未绑定时挂点全空安全跳过） */
    private SpanCollector spanCollector = new SpanCollector();

    @Autowired(required = false)
    void setSpanCollector(SpanCollector spanCollector) {
        this.spanCollector = spanCollector;
    }

    /** AV-2：并发查询协衡协作件（optional 注入，bean 缺省=协衡关闭，构造签名零变更——MR-D2 先例） */
    private QueryCoalescer<RetrievedSearchDoc> queryCoalescer;

    /** AV-2：optional 注入并发查询协衡协作件（BL-5b 泛型定界实例=RetrievedSearchDoc） */
    @Autowired(required = false)
    void setQueryCoalescer(QueryCoalescer<RetrievedSearchDoc> queryCoalescer) {
        this.queryCoalescer = queryCoalescer;
    }

    /**
     * S-B2b（L1c）：进入路由层预启 heuristic→hybrid 对冲 future——发射后不管：
     * 收割=策略侧单飞 join（B-2a，HybridRagStrategy.doRetrieve register-or-join 同键去重），
     * 本方法不注册不缓存（QueryTtlCache 契约=仅 dispatch 返回值写入）。
     * F23：orTimeout 超时路径 cancel(true)；预启失败静默（join 者有内联重取兜底）。
     *
     * @return true=预启已发射（供 router=hedged 标签判定）
     */
    private CompletableFuture<List<SearchResult>> maybePrefetchHedge(QueryIntent intent, int topK) {
        if (!hedgeEnabled || hedgeRegistry == null) {
            return null;
        }
        com.agentic.framework.rag.strategy.RagStrategyPort hybrid = strategies.get("hybridRag");
        if (hybrid == null) {
            return null;
        }
        CompletableFuture<List<SearchResult>> future = LlmCallRunner.supplyWithTimeout(
                "knowledge-ragdispatcher-hedge", HEDGE_EXECUTOR, HEDGE_BUDGET_SECONDS, TimeUnit.SECONDS,
                () -> {
                    try {
                        return (List<SearchResult>) hybrid.retrieve(new com.agentic.framework.rag.model.RagQuery(intent.rawQuery(),
                        java.util.Map.of()).withIntentPayload(intent), topK); // CV-I1⑤：attrs 旧键退役
                    } catch (Exception e) {
                        // 预启失败静默：收割方（B-2a join 失败）自带内联重取兜底
                        return null;
                    }
                });
        return future;
    }

    /**
     * Spring 自动注入所有 RagStrategy 实现，key 为 Bean 名。
     *
     * <p>Bean 名：naiveRag / hybridRag / selfRag / correctiveRag；
     * dispatch 按显式类型→Bean 名映射路由（F36/K1）。</p>
     */
    public RagDispatcher(Map<String, RagStrategyPort> strategies,
                         AutoRagRouterAgent autoRagRouterAgent,
                         RagSupervisorAgent ragSupervisorAgent,
                         RagRoutingMetrics metrics,
                         QueryTtlCache<RetrievedSearchDoc> queryTtlCache,
                         Map<String, GatePolicy> gatePoliciesByBeanName) {
        this(strategies, autoRagRouterAgent, ragSupervisorAgent, metrics, queryTtlCache,
                gatePoliciesByBeanName, new RagRouteProperties());
    }

    /** Spring production constructor: bind the six business route keys. */
    @Autowired
    public RagDispatcher(Map<String, RagStrategyPort> strategies,
                         AutoRagRouterAgent autoRagRouterAgent,
                         RagSupervisorAgent ragSupervisorAgent,
                         RagRoutingMetrics metrics,
                         QueryTtlCache<RetrievedSearchDoc> queryTtlCache,
                         Map<String, GatePolicy> gatePoliciesByBeanName,
                         RagRouteProperties routeProperties) {
        this.strategies = strategies;
        this.autoRagRouterAgent = autoRagRouterAgent;
        this.ragSupervisorAgent = ragSupervisorAgent;
        this.metrics = metrics;
        this.queryTtlCache = queryTtlCache;
        this.gatePoliciesByName = rekeyGatePolicies(gatePoliciesByBeanName == null ? Map.of() : gatePoliciesByBeanName);
        this.routeDecider = toDecider(routeProperties);
        this.routeProperties = routeProperties; // CK-C4：热更面字段（两 @Value 键退役）
        log.info("RagDispatcher 初始化, 已注册策略: {}, GatePolicy: {}",
                strategies.keySet(), this.gatePoliciesByName.keySet());
    }

    private static com.agentic.framework.rag.route.RagRouteDecider toDecider(
            RagRouteProperties p) {
        if (p == null) {
            return com.agentic.framework.rag.route.RagRouteDecider.hybridOnly();
        }
        return new com.agentic.framework.rag.route.RagRouteDecider(
                p.getMode(),
                new com.agentic.framework.rag.route.RagRouteDecider.Heuristics(
                        new java.util.LinkedHashSet<>(p.getStructuredMarkers()),
                        new java.util.LinkedHashSet<>(p.getNaiveFriendlyKeywords()),
                        new java.util.LinkedHashSet<>(p.getSelfRagTriggers()),
                        new java.util.LinkedHashSet<>(p.getCorrectiveTriggers()),
                        "hybrid", "naive", "self_rag", "corrective_rag",
                        p.isAllowNaiveSimple()),
                null, 0);
    }

    /** BG-6（E-72 两步法）：GatePolicy 按 name()（缺省=类简名）re-key——beanName 不再做业务键。 */
    private static Map<String, GatePolicy> rekeyGatePolicies(Map<String, GatePolicy> byBeanName) {
        Map<String, GatePolicy> byName = new LinkedHashMap<>();
        byBeanName.forEach((beanName, g) -> {
            if (byName.putIfAbsent(g.name(), g) != null) {
                log.warn("GatePolicy '{}' (bean={}) 重复注册，保留先到实现", g.name(), beanName);
            }
        });
        return byName;
    }

    /**
     * 执行 RAG 检索（F40/P1）
     *
     * @param ragType 策略类型（naive / hybrid / self_rag / corrective_rag）；
     *                null / 空 / "auto" 走启发式路由
     * @param intent  结构化查询意图
     * @param topK    返回结果数
     * @return 检索结果列表
     */
    /*
     * BL-6 零动作裁定（BH-8 纪律）：本方法三步序（get→coalesce→put）经全库 grep 实锚=
     * 唯一实例（无第二消费者共享骨架，模板方法价值前提不成立）；且与 AP-A1 路由观测面
     * （metrics/queryHash/log，P0㉕ 纯观测成果）交织——AbstractCachingRetrieverTemplate
     * 不建，防抽象教条与观测搬迁回归风险。后续出现第二三步序消费者时重开评估。
     */
    /** CM-F2：约束请求 dispatch 重载——约束非空时<b>旁路查询缓存</b>（跳过 queryTtlCache
     *  get/put 与 queryCoalescer：约束面低频精确意图，旁路避免缓存键膨胀与无约束缓存键
     *  错配=正确性缺陷面）+约束经 RagQuery attrs["constraint"] 中立 Object 面下传
     *  （BU-9a attrs 泛化设计=与 intentPayload 同中性；业务侧解包 cast）。
     *  约束空/absent=委托既有 dispatch（字节等价）。 */
    public List<SearchResult> dispatch(String ragType, QueryIntent intent, int topK,
                                       com.travel.knowledge.rag.support.ConstraintRequestParams constraint) {
        if (constraint == null || constraint.absent()) {
            return dispatch(ragType, intent, topK);
        }
        long start = System.currentTimeMillis();
        // 旁路缓存：直接 doDispatch（无 get/coalesce/put）；约束经 attrs["constraint"] 下传
        List<SearchResult> result = doDispatch(ragType, intent, topK, constraint);
        log.info("[RagDispatch] constraint-bypass cache: elapsedMs={} resultCount={}",
                System.currentTimeMillis() - start, result.size());
        return result;
    }

    public List<SearchResult> dispatch(String ragType, QueryIntent intent, int topK) {
        // B1.2：查询级 TTL 缓存——命中且未过期直接返回，miss 走原逻辑后写入；
        // 开关关闭时 get/put 双直通（行为回到无缓存现状）。
        long start = System.currentTimeMillis();
        String cacheKey = QueryCacheKeys.buildKey(ragType, intent, topK);
        // AP-A1：路由观测 queryHash（buildKey 短哈希，避免全量 key 含查询原文进日志）
        String queryHash = Integer.toHexString(cacheKey.hashCode());
        List<RetrievedSearchDoc> cachedDocs = queryTtlCache.get(cacheKey);
        List<SearchResult> cached = cachedDocs == null ? null
                : cachedDocs.stream().map(RetrievedSearchDoc::source).toList();
        if (cached != null) {
            // AP-A1（P0㉕ 纯观测）：TTL 命中路径此前提前 return，旁路 record() 与 [RagRouting]
            // 全部路由观测（AR-10 盲区）——补计数+结构化 INFO，路由行为零变化。
            metrics.recordDispatchRoute("cache_hit");
            log.info("[RagDispatch] queryHash={} routeType={} strategy=cache_hit elapsedMs={} resultCount={}",
                    queryHash, ragType, System.currentTimeMillis() - start, cached.size());
            return cached;
        }
        // AV-2：并发查询协衡——同 cacheKey 在飞请求共享一次计算（P0⑲：键与 QueryTtlCache
        // 同源原样复用）；组件缺省或开关关闭（默认 false，E-33）时直通=无协衡现状。
        List<RetrievedSearchDoc> resultDocs = queryCoalescer == null
                ? toDocs(doDispatch(ragType, intent, topK))
                : queryCoalescer.coalesce(cacheKey, () -> toDocs(doDispatch(ragType, intent, topK)));
        queryTtlCache.put(cacheKey, resultDocs);
        List<SearchResult> result = resultDocs.stream().map(RetrievedSearchDoc::source).toList();
        return result;
    }

    /** BL-5b（E-98）：SearchResult→框架检索面适配（缓存/协衡值形态；出口 source() 还原）。 */
    private static List<RetrievedSearchDoc> toDocs(List<SearchResult> results) {
        return results.stream().map(RetrievedSearchDoc::new).toList();
    }

    private List<SearchResult> doDispatch(String ragType, QueryIntent intent, int topK) {
        return doDispatch(ragType, intent, topK, null);
    }

    /** CM-F2：约束穿传变体——constraint 经 RagQuery attrs["constraint"] 下传策略面。 */
    private List<SearchResult> doDispatch(String ragType, QueryIntent intent, int topK,
                                          com.travel.knowledge.rag.support.ConstraintRequestParams constraint) {
        long start = System.currentTimeMillis();
        String queryHash = Integer.toHexString(QueryCacheKeys.buildKey(ragType, intent, topK).hashCode());
        String type = normalizeType(ragType);
        String router = "explicit";
        String strategyName = type;
        List<SearchResult> result = null;
        // S-B5a：路由层 span（上下文未绑定时空安全跳过——单测/直调路径零影响）
        SpanCollector.Span routingSpan = spanCollector.start("route", "routing");
        // CT-A2（#18）：原始 LLM 路由输出观测旁路——auto 复杂查询 LLM 尝试面回填（最后一次
        // 尝试为准）；heuristic/未尝试=null→attrs 记 "empty"；解析/异常面由路由 agent 记 "parse-error"
        java.util.concurrent.atomic.AtomicReference<String> llmRawRef =
                new java.util.concurrent.atomic.AtomicReference<>();
        boolean hedgeLaunched = false;
        // S 审计修复：收割变量提升到外层作用域（heuristic 兜底分支需访问）
        java.util.concurrent.CompletableFuture<List<SearchResult>> hedgeFuture = null;
        long deadline = 0L;

        if ("auto".equals(type)) {
            // F43/P2.5 + F44/P3：复杂查询按 auto-router 模式依次尝试（A/B），最后启发式兜底。
            if (isComplex(intent)) {
                // S-B2b（L1c）：进入路由层即预启 heuristic→hybrid 对冲（发射后不管，收割=策略侧单飞
                // join，B-2a）；预启直调 retrieve 不走 dispatch——QueryTtlCache 契约"仅返回值写缓存"不变。
                hedgeFuture = maybePrefetchHedge(intent, topK);
                hedgeLaunched = hedgeFuture != null;
                // S 审计修复（2026-09-21）：8s 为路由层总预算（原实现两层串行 6+8s 破预算）；
                // 预启 future 由 dispatcher 持有并在预算内显式收割（原 fire-and-forget + registry
                // 即刻逐出=跑完的结果不可收割，实测 15.6s 未命中对冲）
                deadline = System.currentTimeMillis() + HEDGE_BUDGET_SECONDS * 1000L;
                for (String mode : attemptOrder()) {
                    if (System.currentTimeMillis() >= deadline) {
                        break;
                    }
                    if ("supervisor".equals(mode)) {
                        result = ragSupervisorAgent.route(intent, topK, llmRawRef::set);
                        if (result != null) {
                            router = "supervisor";
                            strategyName = "supervisor";
                            break;
                        }
                    } else {
                        result = autoRagRouterAgent.route(intent, topK, llmRawRef::set);
                        if (result != null) {
                            router = "llm";
                            strategyName = "agent";
                            break;
                        }
                    }
                }
            }
            if (result == null && hedgeLaunched) {
                // S 审计修复：预算内收割对冲 future（超时/异常→cancel(true) F23，交由 heuristic 兜底）
                long remaining = deadline - System.currentTimeMillis();
                log.info("[HedgeHarvest] 进入收割: remaining={}ms done={}", remaining, hedgeFuture.isDone());
                if (remaining > 0) {
                    try {
                        List<SearchResult> harvested = hedgeFuture.get(remaining, TimeUnit.MILLISECONDS);
                        log.info("[HedgeHarvest] 收割返回: size={}", harvested == null ? -1 : harvested.size());
                        if (harvested != null && !harvested.isEmpty()) {
                            result = harvested;
                            router = "hedged";
                            strategyName = "hybrid";
                        }
                    } catch (Exception e) {
                        log.warn("[HedgeHarvest] 收割异常: {}", String.valueOf(e));
                        hedgeFuture.cancel(true);
                    }
                } else {
                    log.warn("[HedgeHarvest] 预算耗尽取消对冲");
                    hedgeFuture.cancel(true);
                }
            }
            if (result == null) {
                strategyName = heuristicRoute(intent);
                router = "heuristic";
                result = dispatchByName(strategyName, intent, topK, constraint);
                // S-B2b：对冲胜出——预启已发射且兜底命中 hybrid（收割或重取均为对冲策略生效），
                // router=hedged 标签（E-47 §八⑥ 授权新增）；metrics 仍单次记录。
                if (hedgeLaunched && "hybrid".equals(strategyName) && result != null) {
                    router = "hedged";
                }
            }
        } else {
            result = dispatchByName(type, intent, topK, constraint);
        }

        if (routingSpan != null) {
            Map<String, Object> attrs = new java.util.LinkedHashMap<>();
            attrs.put("ragType", type);
            attrs.put("router", router);
            attrs.put("strategy", strategyName);
            attrs.put("hedgeLaunched", hedgeLaunched);
            attrs.put("router_raw_output", capRawOutput(llmRawRef.get()));
            spanCollector.end(routingSpan, "ok", attrs);
        }
        metrics.record(router, strategyName, System.currentTimeMillis() - start);
        // AP-A1（P0㉕ 纯观测）：dispatch 层路由计数，strategy 实名分桶（TTL 命中在 dispatch() 记 cache_hit）
        metrics.recordDispatchRoute(strategyName);
        // F43/P2.5：单条结构化路由日志（意图快照 + 路由方式 + 策略 + 耗时 + 结果数）；AP-A1 增 queryHash 字段。
        log.info("[RagRouting] queryHash={} intent={} router={} strategy={} elapsedMs={} resultCount={}",
                queryHash, JsonUtils.toJson(intent), router, strategyName,
                System.currentTimeMillis() - start, result == null ? 0 : result.size());
        return result;
    }

    /** CW-K4：路由策略注册表（optional=直构测试零破坏）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.travel.knowledge.rag.service.route.RagRouterRegistry ragRouterRegistry;

    /**
     * P3 / CW-K4：auto 复杂查询的尝试顺序（优先委托 RagRouterRegistry，直构兜底保持原语义）。
     */
    private List<String> attemptOrder() {
        if (ragRouterRegistry != null) {
            var router = ragRouterRegistry.find("auto");
            if (router.isPresent()) {
                return router.get().attemptOrder(autoRouterMode());
            }
        }
        String mode = autoRouterMode() == null ? "supervisor" : autoRouterMode().toLowerCase();
        // S 审计修复：单层化——hedge 收割承担兜底（原 agent+supervisor 两层串行 6+8s 超 8s 总预算）
        return switch (mode) {
            case "agent" -> List.of("agent");
            case "heuristic" -> List.of();
            default -> List.of("supervisor");
        };
    }

    /** CT-A2（#18）：原始路由输出预截断（UTF-8 600 字节安全界）——attrs 总量保持
     *  SpanCollector 既有单 span 2KB 预算内（router/strategy 键不被 {truncated,preview}
     *  整体替换；超预算兜底仍由 drainSpansJson 既有机制执行=截断工具复用语义）。
     *  null/空白（未尝试/无输出）记 sentinel "empty"。包级 static=单测直连。 */
    static String capRawOutput(String raw) {
        if (raw == null || raw.isBlank()) {
            return "empty";
        }
        byte[] bytes = raw.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (bytes.length <= 600) {
            return raw;
        }
        int cut = 600;
        while (cut > 0 && (bytes[cut] & 0xC0) == 0x80) {
            cut--;
        }
        return new String(bytes, 0, cut, java.nio.charset.StandardCharsets.UTF_8) + "…";
    }

    /**
     * 是否值得走 LLM 路由（复杂/多意图判断，F42/P2）。
     *
     * <p>BY-1c 降本收紧：city+type 结构化且无 keywords 且 raw≤12 字=浏览型查询，
     * 直接 heuristic 直路（默认 HYBRID_ONLY=hybrid，省 1 次 LLM 路由调用）；
     * 回归面=五例单测（结构化短路/带 keywords 仍 LLM/寒暄 self_rag/复杂兜底 hybrid/
     * 浏览型短路后仍 hybrid）。</p>
     */
    private boolean isComplex(QueryIntent intent) {
        if (intent == null) {
            return false;
        }
        boolean structuredBrowse = StringUtils.hasText(intent.city())
                && StringUtils.hasText(intent.type())
                && (intent.keywords() == null || intent.keywords().isEmpty())
                && intent.rawQuery() != null && intent.rawQuery().length() <= 12;
        if (structuredBrowse) {
            return false;
        }
        return StringUtils.hasText(intent.city())
                || StringUtils.hasText(intent.type())
                || intent.freeOnly()
                || (intent.keywords() != null && intent.keywords().size() > 2)
                || (intent.rawQuery() != null && intent.rawQuery().length() > 12);
    }

    private String normalizeType(String ragType) {
        if (ragType == null || ragType.isBlank() || "auto".equalsIgnoreCase(ragType)) {
            return "auto";
        }
        return ragType.toLowerCase();
    }

    /**
     * auto 启发式路由（P1）：
     * 含结构化约束（城市/类型/免费）→ hybrid；纯简单关键词（≤2 个）→ naive；其余 hybrid。
     * S-A1/A-3（naive 补门控）：simple 分支 naive→hybrid——短离域查询同样过 rerank+gate，
     * 不再注入无低置信标记的垃圾卡（原 naive 单路 BM25 绕开门控实证，20260920 三进程日志 P2-④）。
     */
    private String heuristicRoute(QueryIntent intent) {
        // BU-9b-ii：启发式路由委托框架决策器（HYBRID_ONLY 缺省=现状恒 hybrid
        // 逐字节等价；KEYWORD_GATED+naive 放行为参数面，缺省不动）
        return routeDecider.decideHeuristic(intent.rawQuery());
    }

    private List<SearchResult> dispatchByName(String type, QueryIntent intent, int topK,
            com.travel.knowledge.rag.support.ConstraintRequestParams constraint) {
        // F36/K1：显式类型 → Bean 名映射，避免 self_rag → self_ragRag 拼错导致静默回退 hybrid。
        String beanName = toBeanName(type);
        com.agentic.framework.rag.strategy.RagStrategyPort strategy = strategies.get(beanName);

        if (strategy == null) {
            log.warn("未找到 RAG 策略: {}, 回退到默认: {}", type, defaultType);
            strategy = strategies.get(toBeanName(defaultType));
        }

        if (strategy == null) {
            throw new BusinessException(ErrorCode.RAG_ERROR, "RAG 检索失败: 未找到 RAG 策略: " + type + " (默认: " + defaultType + ")");
        }

        log.info("[RagDispatcher] type={}, strategy={}", type, strategy.getClass().getSimpleName());
        // CJ-E5 轮二：Port 面 retrieve(RagQuery)——intent 经 withIntentPayload 挂载（E5a 桥）
        // CM-F2：约束非空时 attrs["constraint"] 中立 Object 面同挂（BU-9a attrs 泛化设计）
        java.util.Map<String, Object> attrs = new java.util.LinkedHashMap<>();
        attrs.put("intent", intent);
        if (constraint != null && !constraint.absent()) {
            attrs.put("constraint", constraint);
        }
        return (List<SearchResult>) strategy.retrieve(
                new com.agentic.framework.rag.model.RagQuery(intent.rawQuery(), attrs)
                        .withIntentPayload(intent), topK);
    }

    /**
     * ragType → Spring Bean 名显式映射。
     * naive→naiveRag、hybrid→hybridRag、self_rag→selfRag、corrective_rag→correctiveRag；
     * 其余未知类型保持 type+"Rag"（查不到时走回退默认逻辑）。
     */
    private String toBeanName(String type) {
        if ("self_rag".equals(type)) {
            return "selfRag";
        }
        if ("corrective_rag".equals(type)) {
            return "correctiveRag";
        }
        return type + "Rag";
    }

    /**
     * 获取已注册的策略列表
     */
}
