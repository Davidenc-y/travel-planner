package com.travel.domain.pipeline.route;
import com.travel.domain.pipeline.CityCorpusCache;

import com.travel.domain.pipeline.ChatRoutingStep;
import com.travel.domain.pipeline.CityPrecheckMessages;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import com.travel.domain.agent.executors.StreamRouteSupport;
import com.travel.common.config.ChatIntent;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.agentic.framework.stream.cancellation.TurnInterruptedException;
import com.agentic.framework.workflow.support.GroundingChecker;
import com.travel.domain.workflow.ContextEnrichmentPort;
import com.travel.domain.workflow.ArtifactConflictPort;
import com.travel.domain.workflow.ArtifactSyncPort;
import com.travel.domain.agent.TravelSupervisorAgent;
import com.travel.domain.service.support.ModelCircuitExceptionSupport;
import com.travel.domain.service.support.ModelQuotaExceptionSupport;
import com.travel.memory.knowledge.RagQualityCounters;
import com.travel.domain.memory.SessionKnowledgeWriter;
import com.travel.domain.memory.SessionContextChunker;

import lombok.extern.slf4j.Slf4j;
import com.agentic.framework.core.observe.DegradationRecorder;

/**
 * BJ-12：supervisor 组路由（PLANNING/REFINE；方法体自 ChatRoutingStep default 分支逐字迁移，
 * 含 AL-2 前置止损/M6-18 图流降级/M8 系列后处理与四 helper——helpers 随分支唯一消费方迁入）。
 * 异常路径 token 部分累积漂移披露：原 route() catch 携带部分 aiTokens，本组抛出由
 * ChatRoutingStep 编排层 catch 统一兜底（token=0），失败面语义不变。
 */
@Slf4j
@Component
@org.springframework.core.annotation.Order(3)
public class SupervisorRouteHandler implements IntentRouteHandler {

    private final TravelSupervisorAgent supervisorAgent;
    private final com.travel.domain.pipeline.CityCorpusCache cityCorpusCache;
    private final GroundingChecker groundingChecker;
    private final SessionKnowledgeWriter sessionKnowledgeWriter;
    private final SessionContextChunker sessionContextChunker;
    private final com.travel.common.trace.SpanCollector spanCollector;
    /** CR-A4：景点名超链接标注器（disabled=直通原文字节等价） */
    private final com.travel.domain.render.AttractionLinkAnnotator attractionLinkAnnotator;
    /** BW-4b：节点产物台账（optional；缺失=降级重跑门控退回旧行为） */
    private volatile com.travel.domain.memory.SupervisorResultLedger resultLedger;

    /**
     * R7（BO-2a）：业务侧开关归业务载体（禁入框架镜像，红线㊱）——本类对 legacy
     * ChatStreamProperties 的唯一用途即此开关（M6-18），迁后零 Properties 注入；
     * 双读缺省 false=原缺省；三面现值 false（chat yml/local/Nacos 键未开），开启须专页实弹。
     */
    @Value("${agentic.chat.planning-graph-stream:false}")
    private boolean planningGraphStreamEnabled = false;

    @Value("${travel.chat.supervisor.conflict-observe.enabled:true}")
    private boolean conflictObserveEnabled = true;

    /** CI-B4（CH E2E D2）：冲突软披露开关（默认 false=现行为逐字节等价；回退键）。 */
    @Value("${travel.chat.supervisor.conflict-observe.disclose:false}")
    private boolean conflictDiscloseEnabled = false;

    @Value("${travel.chat.supervisor.itinerary-writeback.enabled:true}")
    private boolean itineraryWritebackEnabled = true;

    @Value("${travel.rag.city-precheck.enabled:false}")
    private boolean cityPrecheckEnabled = false;

    private RagQualityCounters ragQualityCounters;

    private ArtifactConflictPort itineraryConflictPort;

    private ArtifactSyncPort itineraryVersionPort;

    /** CN-B3d：锚定面（optional；缺失=fail-open 放行——双端口任一缺失语义） */
    private com.travel.memory.anchor.SessionAnchorStore refineAnchorStore;
    /** CN-B4b：质量门三开关+占位词表（optional；缺失=门直通=旧行为） */
    private com.travel.domain.config.QualityGateProperties qualityGateProperties;
    private com.travel.common.config.ChatWordLists chatWordLists;

    /** CN-B4b：占位词表读取（ChatWordLists 缺失=空表=占位面零计数）。 */
    private java.util.List<String> placeholderWords() {
        return chatWordLists == null
                ? java.util.List.of() : chatWordLists.getQualityGate().getPlaceholderWords();
    }

    /** CN-B4b：注入面（optional；同 refineAnchorStore 先例，生产由组件扫描装配）。 */
    @Autowired(required = false)
    void setQualityGateForTest(com.travel.domain.config.QualityGateProperties gate,
                               com.travel.common.config.ChatWordLists wordLists) {
        this.qualityGateProperties = gate;
        this.chatWordLists = wordLists;
    }

    private ContextEnrichmentPort chatWeatherContextPort;

    /** 旧 6 参便捷构造保留（测试直构调用点零改动）——disabled 标注器=标注面字节等价。 */
    public SupervisorRouteHandler(TravelSupervisorAgent supervisorAgent,
                                  CityCorpusCache cityCorpusCache,
                                  GroundingChecker groundingChecker,
                                  SessionKnowledgeWriter sessionKnowledgeWriter,
                                  SessionContextChunker sessionContextChunker,
                                  com.travel.common.trace.SpanCollector spanCollector) {
        this(supervisorAgent, cityCorpusCache, groundingChecker, sessionKnowledgeWriter,
                sessionContextChunker, spanCollector,
                new com.travel.domain.render.AttractionLinkAnnotator(false, 12));
    }

    /** CR-A4：主构造（Spring 面直构；多构造器显式 @Autowired 主构造器=P0 反模式合规）。 */
    @org.springframework.beans.factory.annotation.Autowired
    public SupervisorRouteHandler(TravelSupervisorAgent supervisorAgent,
                                  CityCorpusCache cityCorpusCache,
                                  GroundingChecker groundingChecker,
                                  SessionKnowledgeWriter sessionKnowledgeWriter,
                                  SessionContextChunker sessionContextChunker,
                                  com.travel.common.trace.SpanCollector spanCollector,
                                  com.travel.domain.render.AttractionLinkAnnotator attractionLinkAnnotator) {
        this.supervisorAgent = supervisorAgent;
        this.cityCorpusCache = cityCorpusCache;
        this.groundingChecker = groundingChecker;
        this.sessionKnowledgeWriter = sessionKnowledgeWriter;
        this.sessionContextChunker = sessionContextChunker;
        this.spanCollector = spanCollector;
        this.attractionLinkAnnotator = attractionLinkAnnotator;
    }

    @Autowired(required = false)
    void setRagQualityCounters(RagQualityCounters ragQualityCounters) {
        this.ragQualityCounters = ragQualityCounters;
    }

    /** BW-4b：节点产物台账（optional setter 注入，ragQualityCounters 同款；缺失=门控退回旧行为） */
    @Autowired(required = false)
    void setSupervisorResultLedger(com.travel.domain.memory.SupervisorResultLedger ledger) {
        this.resultLedger = ledger;
    }

    /** BW-4b：降级阻塞重跑模式（auto/always/never，默认 auto=决策点④）。包私有 setter=单测直赋（E-4） */
    @Value("${travel.chat.supervisor.degrade-rerun:auto}")
    String degradeRerun = "auto";

    void setDegradeRerunForTest(String mode) {
        this.degradeRerun = mode;
    }

    @Autowired(required = false)
    void setItineraryConflictPort(ArtifactConflictPort itineraryConflictPort) {
        this.itineraryConflictPort = itineraryConflictPort;
    }

    @Autowired(required = false)
    public void setChatWeatherContextPort(ContextEnrichmentPort chatWeatherContextPort) {
        this.chatWeatherContextPort = chatWeatherContextPort;
    }

    /** CK-D7: weather segment sanitize port (optional injection = MemorySanitizerWiring
     * same-source; null = direct-construction original behavior). */
    private com.agentic.framework.core.content.ContentSanitizerPort weatherSanitizer;

    @Autowired(required = false)
    public void setWeatherSanitizer(com.agentic.framework.core.content.ContentSanitizerPort weatherSanitizer) {
        this.weatherSanitizer = weatherSanitizer;
    }

    /** CL-B1：输出面外泄扫描 Port（optional 注入=weatherSanitizer 同款；null=直构原行为；
     *  键控默认 false 时实现侧返回 clean=零行为）。 */
    private com.agentic.framework.core.content.OutputSanitizerPort outputSanitizer;

    @Autowired(required = false)
    public void setOutputSanitizer(com.agentic.framework.core.content.OutputSanitizerPort outputSanitizer) {
        this.outputSanitizer = outputSanitizer;
    }

    /** CL-B1：compose-exit 扫描（CO-C7：observe 态=WARN 标记原样返回；redact 态=命中文本
     *  先 redact 再返回；hitFragment=词条非原文不回显；WARN 文案按 action 分支=E-170）。 */
    private String scanOutput(String response, String face) {
        if (outputSanitizer == null || response == null || response.isBlank()) {
            return response;
        }
        var result = outputSanitizer.scan(response);
        if (!result.clean()) {
            if (outputSanitizer.redactAction()) {
                log.warn("[OutputScan] {} 输出面命中外泄词族（已脱敏）: family={}",
                        face, result.family());
                return outputSanitizer.redact(response);
            }
            log.warn("[OutputScan] {} 输出面命中外泄词族（观察期不截断）: family={}",
                    face, result.family());
        }
        return response;
    }

    @Autowired(required = false)
    @Qualifier("artifactSyncAdapter")
    void setItineraryVersionPort(ArtifactSyncPort itineraryVersionPort) {
        this.itineraryVersionPort = itineraryVersionPort;
    }

    /**
     * CN-B3d：锚定面注入（optional；同包测试可达）。
     * <p>CN-audit3 修复（E-168 家族第 7 例，2026-11-14）：原缺 {@code @Autowired}——
     * Spring 不调无注解 setter → 生产 refineAnchorStore 恒 null → REFINE 门恒 fail-open 放行
     * （单测因手动调 setter 通过=装配盲区；实弹复现：删除行程后 REFINE 轮仍建新行程 424）。</p>
     */
    @Autowired(required = false)
    void setRefineAnchorStore(com.travel.memory.anchor.SessionAnchorStore store) {
        this.refineAnchorStore = store;
    }

    /**
     * CN-B3d：REFINE 有效目标判定——端口1=ArtifactSyncPort.findSessionItineraryIds
     * （default null=能力缺失），端口2=锚定面（未注入=缺失）；任一缺失=fail-open 放行；
     * 双端口全在且两面皆空=无效目标（降级）。端口异常按缺失处理（fail-open）。
     */
    private boolean hasValidRefineTarget(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return true;
        }
        boolean port1Present = false;
        try {
            java.util.List<Long> ids = itineraryVersionPort == null
                    ? null : itineraryVersionPort.findSessionItineraryIds(sessionId);
            if (ids != null) {
                port1Present = true;
                if (!ids.isEmpty()) {
                    return true;
                }
            }
        } catch (Exception e) {
            log.debug("[ChatRouting][refine-gate] 端口1查询异常按缺失处理: sessionId={}", sessionId);
        }
        boolean port2Present = refineAnchorStore != null;
        if (port2Present) {
            try {
                if (!refineAnchorStore.getAnchors(sessionId).isEmpty()) {
                    return true;
                }
            } catch (Exception e) {
                log.debug("[ChatRouting][refine-gate] 锚定面查询异常按缺失处理: sessionId={}", sessionId);
            }
        }
        // 任一端口缺失=fail-open 放行（02 §五 B3d 逐字）；双端口全在且两面皆空=降级
        return !(port1Present && port2Present);
    }

    @Override
    public String name() {
        return "supervisor";
    }

    @Override
    public boolean supports(ChatIntent intent) {
        return true; // default 组（PLANNING/REFINE 等——三组末位兜底语义，R7 锚）
    }

    @Override
    public ChatRoutingStep.RouteResult answer(RouteContext ctx) throws Exception {
        ChatIntent intent = ctx.intent();
        String composed = ctx.composed();
        Long userId = ctx.userId();
        String sessionId = ctx.sessionId();
        List<Map<String, Object>> sessionHits = ctx.sessionHits();
        var cancellation = ctx.cancellation();
        // CN-B3d：REFINE 有效目标门——目标已删/不存在=固定降级（零 LLM 零图流零写回）
        if (intent == ChatIntent.REFINE && !hasValidRefineTarget(sessionId)) {
            log.info("[ChatRouting][refine-gate] REFINE 无有效目标，降级提示: sessionId={}", sessionId);
            return new ChatRoutingStep.RouteResult(
                    "您提到的行程已删除或不存在，请重新规划或从行程中心选择", 0L, false, null);
        }
        // AL-2：零/薄语料城市前置止损（默认关；开启=消息命中薄语料城市时跳过整图，
        // 模板话术直出+推荐有语料城市；fail-open=缓存不可达即放行原图流）
        boolean cityPrecheckHit = false;
        String response = null;
        long aiTokens = 0;
        Long writtenItineraryId = null;
        if (cityPrecheckEnabled) {
            List<String> thinCities = cityCorpusCache.thinCitiesIn(composed);
            if (!thinCities.isEmpty()) {
                response = com.travel.domain.pipeline.CityPrecheckMessages.thinCorpusReply(
                        thinCities, cityCorpusCache.richCities());
                cityPrecheckHit = true;
                log.info("[ChatRouting][city-precheck] 薄语料城市={} 命中，模板直出（零 LLM 零图流）", thinCities.get(0));
            }
        }
        if (!cityPrecheckHit) {
            // S-C2b：意图写入 trace 上下文——supervisor 墙钟按预算档收紧（只紧不松）
            if (com.agentic.framework.trace.core.TraceContext.active()) {
                com.agentic.framework.trace.core.TraceContext.current().budgetIntent = intent.name();
            }
            // CM-A7：台账绑定透传——ledger 在位=5 参绑定重载（阻塞并行面合格产物记录）；
            // ledger 缺省=3 参旧调逐字节（无台账可记录，绑定无消费面）
            TravelSupervisorAgent.PlanningResult result;
            // CR-A1：阻塞分支 thinkingSink 接线——ctx 无通道=NOOP（executor 引用相等跳过构造，字节等价）
            java.util.function.BiConsumer<String, String> think = ctx.thinkingSink() == null
                    ? com.travel.domain.agent.executors.SupervisorGraphExecutor.NOOP_SINK : ctx.thinkingSink();
            if (resultLedger != null) {
                result = supervisorAgent.executePlanningWithUsage(
                        withWeather(intent, composed), userId, cancellation,
                        new com.travel.domain.memory.ResumeBinding(sessionId, ctx.clientMessageId(),
                                // CR-B1/E-184②：消费前种子质检（H1——带病 routePlan/budgetEstimate 剔除→节点重跑）
                                com.travel.domain.agent.executors.StreamRouteSupport.filterSeedByQuality(
                                        ctx.resumeSeed() == null ? java.util.Map.of() : ctx.resumeSeed(),
                                        placeholderWords(), qualityGateProperties)),
                        resultLedger, think);
            } else {
                result = supervisorAgent.executePlanningWithUsage(
                        withWeather(intent, composed), userId, cancellation, think);
            }
            response = result.answer();
            // F27：assistant 消息 tokens = 本次全部 LLM 调用的真实 totalTokens 之和
            aiTokens = result.totalTokens();
            // M8-2 引用校验 + S-D1 未命中标注 + S-D2 幻觉计数（AA-7：共用段收敛
            // StreamRouteSupport，方法体逐字搬运）
            response = com.travel.domain.agent.executors.StreamRouteSupport.annotateGroundingWithCount(
                    groundingChecker, composed, response, ragQualityCounters);
            // M8-6：REFINE 保留性观测（原行程 vs 新输出静默丢失率写 trace）
            if (intent == ChatIntent.REFINE) {
                com.travel.domain.agent.render.SupervisorResponseSupport.recordRetention(
                        groundingChecker, sessionHits, response);
            }
            // M8-9：行程生成后写入 itinerary_day 切片（REFINE 覆盖旧版本）
            // CI-B4：消费返回值——disclose=true 时最终响应尾部追加冲突软提示（false=原样）
            response = observeConflictIfEnabled(composed, response, result.routePlanJson());
            // CN-B4b：质量门软提示前置——拒绝=追加文案+零写回零切片（L-1 退化入库面同律）
            String qualityNotice = com.travel.domain.agent.executors.StreamRouteSupport.writebackQualityGateNotice(
                    result.routePlanJson(), placeholderWords(), qualityGateProperties);
            // CN-B4c：ERROR 冲突硬阻断（P1-03 裁决；errorConflictBlock 默认 true）
            String conflictNotice = qualityNotice == null
                    ? com.travel.domain.agent.executors.StreamRouteSupport.conflictBlockNotice(
                            itineraryConflictPort, result.routePlanJson(), composed, qualityGateProperties)
                    : null;
            String blockingNotice = qualityNotice != null ? qualityNotice : conflictNotice;
            if (blockingNotice != null) {
                log.info("[ChatRouting][writeback-block] 跳过写回并软提示: sessionId={}, kind={}",
                        sessionId, qualityNotice != null ? "quality" : "conflict");
                response = response + "\n" + blockingNotice;
            } else {
                // CP-A1（E-178 候选·写回终检律）：写回前最后取消检查（Redis 外查随既有实例；
                // null→NOOP 归一=route() 入口同款先例，测试直构 ctx 无取消令牌零影响）
                // ——graph 返回后取消信号迟到的最后一道闸（F-1 幽灵建程根除；TIE 上抛走既有中断收尾）
                (cancellation == null ? com.agentic.framework.stream.cancellation.TurnCancellation.NOOP
                        : cancellation).throwIfCancelled();
                writeItineraryChunks(sessionId, result.routePlanJson());
                writtenItineraryId = writebackIfEnabled(intent, userId, sessionId, composed,
                        result.routePlanJson(), result.budgetJson());
            }
            // CR-A2：写回事件发射（仅行程产物在场的轮次——direct/无产物轮无写回语义不发射）
            if (result.routePlanJson() != null) {
                think.accept("writeback", writtenItineraryId == null
                        ? "行程未写回（质量门/无行程产物）" : "行程已保存（#" + writtenItineraryId + "）");
            }
            // CR-A4：景点名超链接标注（grounding/冲突/质量门拼接后、scanOutput 前；三面强制①）
            response = attractionLinkAnnotator.annotate(response,
                    com.travel.domain.render.AttractionLinkAnnotator.candidateNamesOf(composed));
        }
        response = scanOutput(response, "compose-exit"); // CL-B1：最终响应组装后单点扫描（CO-C7：redact 态返回脱敏文本）
        return new ChatRoutingStep.RouteResult(response, aiTokens, false, writtenItineraryId);
    }

    @Override
    public ChatRoutingStep.StreamRouteResult answerStream(RouteContext ctx) {
        ChatIntent intent = ctx.intent();
        String composed = ctx.composed();
        Long userId = ctx.userId();
        String sessionId = ctx.sessionId();
        List<Map<String, Object>> sessionHits = ctx.sessionHits();
        var cancellation = ctx.cancellation();
        // CN-B3d：REFINE 有效目标门（流式路径镜像——语义与 answer 逐字对齐）
        if (intent == ChatIntent.REFINE && !hasValidRefineTarget(sessionId)) {
            log.info("[ChatRouting][refine-gate] REFINE 无有效目标，降级提示: sessionId={}", sessionId);
            return new ChatRoutingStep.StreamRouteResult(
                    "您提到的行程已删除或不存在，请重新规划或从行程中心选择", 0, false, false);
        }
        Consumer<String> sink = ctx.tokenSink() == null ? t -> {
        } : ctx.tokenSink();
        BiConsumer<String, String> think = ctx.thinkingSink() == null ? (s, m) -> {
        } : ctx.thinkingSink();
        // AR-6（2026-09-30 审计实弹修复）：流式生产路径不经 route() 的 AL-2 前置闸门
        // （graph-stream 开启时本分支早于阻塞降级返回）——闸门镜像至 routeStream，
        // 语义与 route() 逐字对齐：薄语料城市命中=模板直出零 LLM 零图流。
        if (cityPrecheckEnabled) {
            List<String> thinCities = cityCorpusCache.thinCitiesIn(composed);
            if (!thinCities.isEmpty()) {
                String reply = com.travel.domain.pipeline.CityPrecheckMessages.thinCorpusReply(
                        thinCities, cityCorpusCache.richCities());
                log.info("[ChatRouting][city-precheck] 薄语料城市={} 命中，模板直出（零 LLM 零图流，stream 路径）",
                        thinCities.get(0));
                return new ChatRoutingStep.StreamRouteResult(reply, 0, false, false);
            }
        }
        // M6-18：图级流式开关（默认关；开启前需 golden 验证），失败自动降级阻塞
        if (planningGraphStreamEnabled) {
            // M6-38：用户停止（SSE abort）会让图流线程收到 InterruptedException——
            // 此时必须终止，不得降级阻塞再启动一轮完整 LLM 规划
            try {
                TravelSupervisorAgent.StreamPlanningResult r;
                if (ctx.resumeSeed() == null) {
                    r = supervisorAgent.streamPlanningWithUsage(
                            withWeather(intent, composed),
                            userId, sessionId, think, sink, cancellation);
                } else {
                    // T-5c：种子非空=同键重试细粒度续跑（框架 Map 入口种子化）；
                    // CR-B1/E-184②：消费前种子质检（H1——带病 routePlan/budgetEstimate 剔除→节点重跑）
                    r = supervisorAgent.streamPlanningWithUsage(
                            withWeather(intent, composed),
                            userId, sessionId, think, sink, cancellation,
                            com.travel.domain.agent.executors.StreamRouteSupport.filterSeedByQuality(
                                    ctx.resumeSeed(), placeholderWords(), qualityGateProperties));
                }
                // W-5：graph-stream 分支补 S-D1 未命中标注——静态核实证伪（本分支
                // 此前仅 recordGrounding 观测，"（非知识库来源，请核实）"标注在
                // 流式默认路径缺失，与阻塞 route() default 分支不对齐）。
                // 仅改最终全文/落库文本（SSE 已发出 token 无法追溯），实弹归待审计
                // AA-7：引用校验+标注+计数共用段收敛 StreamRouteSupport（逐字搬运）
                String annotatedAnswer = com.travel.domain.agent.executors.StreamRouteSupport.annotateGroundingWithCount(
                        groundingChecker, composed, r.answer(), ragQualityCounters);
                // M8-6 流式镜像：REFINE 保留性观测（原行程 vs 新输出静默丢失率写 trace）
                if (intent == ChatIntent.REFINE) {
                    com.travel.domain.agent.render.SupervisorResponseSupport.recordRetention(
                            groundingChecker, sessionHits, annotatedAnswer);
                }
                // CI-B4：消费返回值——disclose=true 时最终全文尾部追加冲突软提示（false=原样）
                annotatedAnswer = observeConflictIfEnabled(composed, annotatedAnswer, r.routePlanJson());
                // CN-B4b：流式镜像（阻塞面同口径——notice 拒绝=追加+零写回零切片）
                String qualityNotice = com.travel.domain.agent.executors.StreamRouteSupport.writebackQualityGateNotice(
                        r.routePlanJson(), placeholderWords(), qualityGateProperties);
                Long writtenId;
                // CN-B4c：流式镜像（notice 链扩展——ERROR 冲突阻断同律）
                String conflictNotice = qualityNotice == null
                        ? com.travel.domain.agent.executors.StreamRouteSupport.conflictBlockNotice(
                                itineraryConflictPort, r.routePlanJson(), composed, qualityGateProperties)
                        : null;
                String blockingNotice = qualityNotice != null ? qualityNotice : conflictNotice;
                if (blockingNotice != null) {
                    log.info("[ChatRouting][writeback-block] 跳过写回并软提示: sessionId={}, kind={}",
                            sessionId, qualityNotice != null ? "quality" : "conflict");
                    annotatedAnswer = annotatedAnswer + "\n" + blockingNotice;
                    writtenId = null;
                } else {
                    // CP-A1（E-178 候选·写回终检律）：流式镜像同闸（answer 面逐字对齐；null→NOOP
                    // 归一同 answer 面；TIE 经既有 catch(TurnInterruptedException) 上抛，禁降级阻塞重跑）
                    (cancellation == null ? com.agentic.framework.stream.cancellation.TurnCancellation.NOOP
                            : cancellation).throwIfCancelled();
                    writeItineraryChunks(sessionId, r.routePlanJson());
                    writtenId = writebackIfEnabled(intent, userId, sessionId, composed,
                            r.routePlanJson(), r.budgetJson());
                }
                // CR-A2：写回事件发射（仅行程产物在场的轮次——无产物轮无写回语义不发射）
                if (r.routePlanJson() != null) {
                    think.accept("writeback", writtenId == null
                            ? "行程未写回（质量门/无行程产物）" : "行程已保存（#" + writtenId + "）");
                }
                // CR-A4：景点名超链接标注（三面强制②——grounding/冲突/质量门拼接后、scanOutput 前）
                annotatedAnswer = attractionLinkAnnotator.annotate(annotatedAnswer,
                        com.travel.domain.render.AttractionLinkAnnotator.candidateNamesOf(composed));
                annotatedAnswer = scanOutput(annotatedAnswer, "compose-exit-stream"); // CL-B1：流式最终全文组装后扫描（CO-C7：redact 态返回脱敏文本）
                return new ChatRoutingStep.StreamRouteResult(annotatedAnswer, r.totalTokens(),
                        r.fallback(), true, writtenId);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new TurnInterruptedException("轮次已中断");
            } catch (TurnInterruptedException e) {
                // M6-46：中断终止必须上抛——不得被内层 catch(Exception)
                // 吞掉后误走"降级阻塞"（M6-38 语义；blockUntilDone 现直接
                // 抛 TurnInterruptedException，此分支覆盖运行态）
                throw e;
            } catch (Exception e) {
                // M8-9i：额度不足不得降级阻塞重跑（会再次 403 且多耗请求），
                // 直接上抛由外层统一转换
                // BU-1（E-111 三分）：限流（429 状态级）→40301 先于额度判定，
                // 且同样禁入降级阻塞重跑（限流重跑只会再 429）
                ModelCircuitExceptionSupport.rethrowIfCircuitOpen(e);
                ModelQuotaExceptionSupport.rethrowIfRateLimited(e);
                ModelQuotaExceptionSupport.rethrowIfQuotaExceeded(e);
                // BW-4b（决策点④核准）：降级阻塞重跑护栏——always=旧行为；never=永不阻塞重跑；
                // auto（默认）=查台账：零节点产物→允许重跑（旧行为），存在部分产物→优雅失败轮
                //（BusinessException 50000 稳定文案经 routeStream 编码异常通道透传=error 帧，
                // token 用量经拦截器照常落库）。javadoc 披露：失败路径成功率语义自本键起变更
                //（部分产物轮不再计入"阻塞重跑成功"样本）。
                if (!"always".equals(degradeRerun)) {
                    if (!"auto".equals(degradeRerun)) {
                        log.warn("[ChatRouting][degrade-rerun] mode=never，图流失败不阻塞重跑，本轮优雅失败");
                        throw degradeRerunFailure();
                    }
                    java.util.Map<String, String> produced = queryLedgerProducts(sessionId, ctx);
                    if (produced == null) {
                        log.warn("[ChatRouting][degrade-rerun] 台账不可用或键缺失，退回允许阻塞重跑（旧行为）");
                    } else if (!produced.isEmpty()) {
                        log.warn("[ChatRouting][degrade-rerun] 图流失败且已有部分节点产物 keys={}，本轮优雅失败（不再阻塞重跑全图）",
                                produced.keySet());
                        throw degradeRerunFailure();
                    }
                }
                log.warn("[ChatRouting][graph-stream] 图流失败，降级阻塞: {}",
                        e.getMessage());
                DegradationRecorder.shared().record("graph_stream_to_blocking");
            }
        }
        // 规划/精调：阻塞式 Supervisor（B1 分块流）——本组同步路径（原 route() default 语义；
        // route() 内 catch 兜底语义随迁：异常→GENERIC 兜底 RouteResult，不向流式外层透传）
        ChatRoutingStep.RouteResult blocking;
        try {
            blocking = answer(ctx);
        } catch (TurnInterruptedException e) {
            // CM-A4：中断不再被通用 catch 吞成 GENERIC 兜底（与上方图流分支 M6-46 同律；
            // 执行器侧 cancel-on-interrupt 键控，键 false 时执行器不抛 TIE=字节等价）
            throw e;
        } catch (Exception e) {
            ModelCircuitExceptionSupport.rethrowIfCircuitOpen(e);
            // BU-1（E-111 三分）：限流→40301 上抛（禁吞成兜底文案，同额度语义）
            ModelQuotaExceptionSupport.rethrowIfRateLimited(e);
            ModelQuotaExceptionSupport.rethrowIfQuotaExceeded(e);
            // CS-C2（修订④）：预算超限→40309 上抛（兜底折叠点 rethrow 族末尾，三折叠点齐配）
            ModelQuotaExceptionSupport.rethrowIfBudgetExceeded(e);
            log.warn("[ChatRouting][graph-stream] 阻塞降级失败兜底: {}", e.getMessage());
            blocking = new ChatRoutingStep.RouteResult(
                    com.travel.domain.service.support.ResponseTexts.GENERIC_ROUTE_FAILURE, 0, true,
                    null, com.travel.domain.agent.support.FallbackReason.classify(e).name());
        }
        // T-2：5 参构造透传 writtenItineraryId（阻塞降级路径回写 id 与图流分支对齐）
        return new ChatRoutingStep.StreamRouteResult(blocking.response(), blocking.aiTokens(),
                blocking.fallback(), false, blocking.writtenItineraryId(), blocking.fallbackReason());
    }

    /** M15-1：PLANNING/REFINE 前拼接天气参考段；不可用时不改变输入。 */
    private String withWeather(ChatIntent intent, String composed) {
        if (intent != ChatIntent.PLANNING && intent != ChatIntent.REFINE
                || composed == null) {
            return composed;
        }
        // M26-F4：注入当前日期上下文（确定性；用户未指定出发日期时禁止编造过去日期）
        // M28-11：标记常量化（ArtifactSyncAdapter 以此为右边界截取用户原始输入）
        java.time.LocalDate today = java.time.LocalDate.now();
        String dow = today.getDayOfWeek().getDisplayName(
                java.time.format.TextStyle.FULL, java.util.Locale.CHINESE);
        String dateLine = "\n" + com.travel.common.prompt.Markers.CURRENT_DATE + today + "（" + dow + "）。用户未指定出发日期时，"
                + "行程日期从今天之后合理选择或用『第N天』相对表述，禁止编造已过去的日期。\n";
        composed = composed + dateLine;
        if (chatWeatherContextPort == null) {
            return composed;
        }
        String weather = chatWeatherContextPort.build(composed);
        if (weather == null || weather.isBlank()) {
            return composed;
        }
        // CK-D7: weather text sanitization (injection-point verified = routing step 8 runs
        // AFTER compose-exit = true bypass; splice pre-pass through ContentSanitizerPort
        // removal-only same-source; null = direct-construction byte-equivalent)
        if (weatherSanitizer != null) {
            weather = weatherSanitizer.sanitize(weather);
        }
        return weather + "\n\n" + composed;
    }
    /**
     * M8-9：把 Supervisor 规划结果按天切片写入当前会话知识（AA-7：方法体迁
     * StreamRouteSupport 逐字搬运，本委托行为零变）。
     */
    private void writeItineraryChunks(String sessionId, String routePlanJson) {
        com.travel.domain.agent.executors.StreamRouteSupport.writeItineraryChunks(sessionKnowledgeWriter, sessionContextChunker,
                sessionId, routePlanJson);
    }

    /**
     * M13-2：聊天规划/REFINE 结果同步为行程资产（AA-7：方法体迁
     * StreamRouteSupport 逐字搬运，本委托行为零变）。
     */
    private Long writebackIfEnabled(ChatIntent intent, Long userId, String sessionId,
                                    String userInput, String routePlanJson, String budgetJson) {
        return com.travel.domain.agent.executors.StreamRouteSupport.writebackIfEnabled(itineraryWritebackEnabled,
                itineraryVersionPort, spanCollector, intent, userId, sessionId, userInput, routePlanJson, budgetJson,
                placeholderWords(), qualityGateProperties);
    }

    /**
     * M9-4：规划成功后做观测级冲突校验（AA-7：方法体迁 StreamRouteSupport
     * 逐字搬运，本委托行为零变）。CI-B4：改返 responseText（disclose 时可能附加提示行）。
     */
    private String observeConflictIfEnabled(String composed, String responseText, String routePlanJson) {
        return com.travel.domain.agent.executors.StreamRouteSupport.observeConflictIfEnabled(conflictObserveEnabled,
                itineraryConflictPort, composed, routePlanJson, responseText, conflictDiscloseEnabled);
    }

    /** BW-4b：优雅失败轮异常——50000 稳定文案（BusinessException=AgenticCodedException，BR-1 通道）。 */
    private com.travel.common.exception.BusinessException degradeRerunFailure() {
        return new com.travel.common.exception.BusinessException(
                com.travel.common.exception.ErrorCode.SYSTEM_ERROR.code(), "系统异常，请稍后重试");
    }

    /** BW-4b：台账产物查询（null/键缺失/异常=null=门控退回旧行为，fail-open 同台账既有语义）。 */
    private java.util.Map<String, String> queryLedgerProducts(String sessionId, RouteContext ctx) {
        if (resultLedger == null || ctx.clientMessageId() == null) {
            return null;
        }
        try {
            return resultLedger.loadAll(sessionId, ctx.clientMessageId());
        } catch (Exception le) {
            log.debug("[ChatRouting][degrade-rerun] 台账查询失败（退回旧行为）: {}", le.getMessage());
            return null;
        }
    }
}