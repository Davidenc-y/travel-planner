package com.travel.domain.pipeline;
import com.travel.domain.pipeline.route.IntentRouteHandler;
import com.travel.domain.pipeline.route.RouteContext;

import com.travel.domain.service.support.ModelCircuitExceptionSupport;
import com.travel.domain.service.support.ModelQuotaExceptionSupport;
import com.travel.domain.service.support.ResponseTexts;


import com.travel.domain.agent.support.DestinationContext;
import com.travel.domain.agent.support.FallbackReason;
import com.travel.common.config.ChatIntent;
import com.travel.common.config.ChatWordLists;
import com.travel.common.prompt.Markers;
import com.travel.common.trace.SpanCollector;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;

import com.agentic.framework.stream.cancellation.TurnCancellation;
import com.agentic.framework.stream.cancellation.TurnInterruptedException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * M3-17：MessagePipeline 步骤 8「路由」。
 * 意图分派（recall/direct/supervisor）从 ChatService 抽出为独立可测步骤。
 *
 * <p>BJ-12：三组路由体迁移至 {@link RecallRouteHandler}/{@link DirectRouteHandler}/
 * {@link SupervisorRouteHandler}（第 8 SPI，R7 三组实锚）；本类只剩编排——ctx 组装、
 * Map 分派（E-72 supports 谓词）、取消检查、异常兜底与计时观测；routerOf 改读
 * handler name()（SPI 业务键）。异常路径 token 部分累积漂移披露：原 case 内已累积
 * 的 aiTokens 在异常兜底时归零（兜底面语义不变，成功面逐字等价）。</p>
 */
@Slf4j
@Component
public class ChatRoutingStep implements ChatPipelineStep {

    /** S-B6c：Span 采集挂点（Z-4e：构造注入统一——SpanCollector 为 @Component bean，注入语义与 optional setter 等价） */
    private final SpanCollector spanCollector;

    /** CH-A1（E-148）：本轮城判定词表经 yml 单源 ChatWordLists（fact.cities，361 城 CI-B5）——text.CityNames 已删 */
    private final ChatWordLists chatWordLists;

    /** BJ-12：意图路由 SPI Map（E-72 两步：Spring @Order List 注入→name() 重键 LinkedHashMap 保序→supports 分派）。 */
    private final Map<String, IntentRouteHandler> routeHandlers;

    /** T-1a：锚定目的地读取依赖（optional 注入，null=读不到目的地→runWith(null) 行为等价现状） */
    private com.travel.memory.facade.MemoryFacade memoryFacade;

    private com.travel.memory.anchor.ItineraryBriefPort itineraryBriefPort;

    /** BX-1b（F-4）：检索本轮城市优先开关（默认 true；false=恒锚定=旧行为一键回退）。 */
    /** CV-E6：空检索直答开关（默认 false=旧路径；开=knowledge_empty 本轮改判直答——
     *  回答基于 composed 内 rag_abstain_note 一句干净说明，不再出四段空壳卡） */
    @Value("${travel.chat.knowledge-empty-direct:false}")
    private boolean knowledgeEmptyDirect;

    @Value("${travel.chat.attraction-search.turn-city-priority-enabled:true}")
    private boolean turnCityPriorityEnabled = true;

    @Autowired(required = false)
    void setMemoryFacade(com.travel.memory.facade.MemoryFacade memoryFacade) {
        this.memoryFacade = memoryFacade;
    }

    @Autowired(required = false)
    void setItineraryBriefPort(com.travel.memory.anchor.ItineraryBriefPort itineraryBriefPort) {
        this.itineraryBriefPort = itineraryBriefPort;
    }

    /** B3.2：步骤顺序——M3-17 步骤 8「路由」（依据 R7-pipeline-mapping 现发送链步骤序 8，终步序号最大，ChatService :583/:588）。 */
    static final int STEP_ORDER = 8;

    @Override
    public int order() {
        return STEP_ORDER;
    }

    /**
     * 路由结果：应答文本与本次全部 LLM 调用的真实 token 总量（F27 口径）。
     *
     * @param fallback M4-3：true=异常兜底文案（幂等登记 FAILED，重试不重放兜底）
     */
    public record RouteResult(String response, long aiTokens, boolean fallback,
                              Long writtenItineraryId, String fallbackReason) implements RouteOutcome {
        /** M23 前的三参兼容构造。 */
        public RouteResult(String response, long aiTokens, boolean fallback) {
            this(response, aiTokens, fallback, null, null);
        }
        /** CS-C2：四参兼容构造（fallbackReason=null）——既有 4 参调用面零改动。 */
        public RouteResult(String response, long aiTokens, boolean fallback, Long writtenItineraryId) {
            this(response, aiTokens, fallback, writtenItineraryId, null);
        }
    }

    /**
     * M6：流式路由结果。
     *
     * @param streamed true=直答/回顾真 token 流已通过 tokenSink 输出（调用方不再
     *                 onResponse 重复发送）；false=规划/兜底，最终回答由
     *                 onResponse 统一分块输出
     */
    public record StreamRouteResult(String response, long aiTokens, boolean fallback,
                                    boolean streamed, Long writtenItineraryId, String fallbackReason) implements RouteOutcome {
        /** M23 前的四参兼容构造。 */
        public StreamRouteResult(String response, long aiTokens, boolean fallback, boolean streamed) {
            this(response, aiTokens, fallback, streamed, null, null);
        }
        /** CS-C2：五参兼容构造（fallbackReason=null）——既有 5 参调用面零改动。 */
        public StreamRouteResult(String response, long aiTokens, boolean fallback,
                                 boolean streamed, Long writtenItineraryId) {
            this(response, aiTokens, fallback, streamed, writtenItineraryId, null);
        }
    }

    public ChatRoutingStep(com.travel.common.trace.SpanCollector spanCollector,
            List<IntentRouteHandler> handlers, ChatWordLists chatWordLists) {
        this.spanCollector = spanCollector;
        this.chatWordLists = chatWordLists;
        this.routeHandlers = handlers.stream().collect(java.util.stream.Collectors.toMap(
                IntentRouteHandler::name, java.util.function.Function.identity(), (a, b) -> a,
                java.util.LinkedHashMap::new));
    }


    /** CV-C9b：routeHint=DIRECT（聚合事实面）→ PRECISE_CONSTRAINT 改判直答
     *  （DirectRouteHandler/DirectAnswerExecutor 面；其余意图不改判——supervisor 面
     *  不受 shadow/enforce 观测影响）。 */
    /** CV-E6：空检索直答改判——knowledge_empty（候选空=composed 注入 rag_abstain_note）
     *  且开关开 → PLANNING/REFINE 改判 CHAT（DirectAnswerExecutor 基于拒答指引一句干净说明，
     *  不再出〔推荐景点〕四段空壳卡）；其余意图/开关关/trace 非活动=不改判。 */
    public ChatIntent effectiveIntentForEmptyDirect(ChatIntent intent) {
        if (knowledgeEmptyDirect
                && (intent == ChatIntent.PLANNING || intent == ChatIntent.REFINE)
                && com.agentic.framework.trace.core.TraceContext.active()
                && "knowledge_empty".equals(
                        com.agentic.framework.trace.core.TraceContext.current().degradedReason)) {
            return ChatIntent.CHAT;
        }
        return intent;
    }

    public static ChatIntent effectiveIntentForHint(ChatIntent intent) {
        if (intent == ChatIntent.PRECISE_CONSTRAINT
                && com.agentic.framework.trace.core.TraceContext.active()
                && "DIRECT".equals(com.agentic.framework.trace.core.TraceContext.current().trace.getStructQueryRouteHint())) {
            return ChatIntent.CHAT;
        }
        return intent;
    }

    private IntentRouteHandler handlerOf(ChatIntent intent) {
        return routeHandlers.values().stream()
                .filter(h -> h.supports(intent))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("no IntentRouteHandler for " + intent));
    }

    /**
     * 按意图分派：RECALL → 轻量回顾；PROFILE/CHAT/FUNCTIONAL → 入口直答；
     * PLANNING/REFINE → Supervisor 完整规划（F85/F64/F27 语义不变）。
     *
     * @param cancellation M6-42：轮次取消令牌（null 兼容 NOOP）；阻塞路径入口检查，
     *                     规划执行中由拦截器短路 + get 前/后检查兜底
     */
    public RouteResult route(ChatIntent intent, String composed, Long userId,
                             String sessionId,
                             List<Map<String, Object>> sessionHits,
                             TurnCancellation cancellation) {
        // T-1a：入口设锚定目的地上下文（supervisor 执行器同线程读取→metadata 跨线程传递），finally 清理
        return com.travel.domain.agent.support.DestinationContext.runWith(currentDestination(userId, sessionId, intent, composed), () -> {
        TurnCancellation cancel = cancellation == null ? TurnCancellation.NOOP : cancellation;
        long routeStart = System.currentTimeMillis();
        // CV-C9b：routeHint=DIRECT 改判（聚合事实面——直答提示词声明数字只能来自事实段）
        final ChatIntent routedIntent = effectiveIntentForEmptyDirect(effectiveIntentForHint(intent));
        RouteResult out;
        IntentRouteHandler handler = handlerOf(routedIntent);
        try {
            // M6-42：路由入口检查（取消后不发起任何 LLM 调用）
            cancel.throwIfCancelled();
            out = handler.answer(new RouteContext(routedIntent, composed, userId, sessionId,
                    sessionHits, cancellation, null, null, null, null));
        } catch (TurnInterruptedException e) {
            // M6-42：中断终止必须向上传递（failTurn + 不落库），不得转为兜底文案
            throw e;
        } catch (com.travel.common.exception.BusinessException e) {
            // CW-H6：JSON 路径补 BW-4b——业务异常直接上抛，与 SSE 路径对齐
            throw e;
        } catch (Exception e) {
            out = fallbackOf(e, "route");
        }
        log.info("[ChatRouting] intent={}, router={}, elapsedMs={}, fallback={}",
                routedIntent, handler.name(), System.currentTimeMillis() - routeStart, out.fallback());
        return out;
        });
    }

    private RouteResult fallbackOf(Exception e, String phase) {
        // M8-9i：模型额度不足必须上抛 40303（前端展示明确提示），
        // 不得吞成“抱歉，请稍后重试”兜底文案
        // BU-1（E-111 三分）：限流（429 状态级）→40301 先于额度判定——
        // 429 错误体含 quota 字样（Throttling.RateQuota）禁入额度类绊线
        ModelCircuitExceptionSupport.rethrowIfCircuitOpen(e);
        ModelQuotaExceptionSupport.rethrowIfRateLimited(e);
        ModelQuotaExceptionSupport.rethrowIfQuotaExceeded(e);
        // CS-C2（修订④）：预算超限→40309 上抛（兜底折叠点 rethrow 族末尾，三折叠点齐配）
        ModelQuotaExceptionSupport.rethrowIfBudgetExceeded(e);
        // T-3b：分类器未命中时的实测类型取证（WARN+DEBUG 均可见；审计相起服读此定位
        // 扩展点，分类器扩展按决策②"实测名适配"授权）
        String diagMsg = String.valueOf(e.getMessage());
        log.warn("[ChatRouting][quota-diag] 兜底前实测异常: class={}, chain={}, msg80={}",
                e.getClass().getName(), chainPreview(e),
                diagMsg.length() > 80 ? diagMsg.substring(0, 80) : diagMsg);
        if (com.travel.domain.agent.support.InterruptCauseSupport.isInterrupt(e)) {
            log.info("Agent 调用失败（中断因由=用户停止/取消路径，降噪）: {}", String.valueOf(e.getClass().getSimpleName()));
        } else {
            log.error("Agent 调用失败", e);
        }
        // W-1a：错误详情补记进 span（TraceContext 未激活时空安全跳过）
        spanCollector.recordError(com.agentic.framework.trace.core.TraceContext.active()
                ? com.agentic.framework.trace.core.TraceContext.current().requestId : null,
                phase, diagMsg);
        return new RouteResult(ResponseTexts.GENERIC_ROUTE_FAILURE, 0, true, null, FallbackReason.classify(e).name());
    }

    /**
     * M6：流式路由分派。
     *
     * <p>RECALL/PROFILE/CHAT/FUNCTIONAL → 真 token 流（tokenSink 逐增量回调）；
     * PLANNING/REFINE → 保持阻塞式 Supervisor，返回 streamed=false 由传输层分块；
     * 异常统一走兜底文案（fallback=true，streamed=false，幂等登记 FAILED）。</p>
     */
    public StreamRouteResult routeStream(ChatIntent intent, String composed, Long userId,
                                         String sessionId,
                                         List<Map<String, Object>> sessionHits,
                                         TurnCancellation cancellation,
                                         Consumer<String> tokenSink,
                                         BiConsumer<String, String> thinkingSink) {
        return routeStream(intent, composed, userId, sessionId, sessionHits, cancellation,
                tokenSink, thinkingSink, null, null);
    }

    /**
     * T-5c：resumeSeed 非空=同键重试（种子经 supervisor 图 state 注入，
     * DedupSubAgentHook 既有语义自动短路已完成子代理）。
     */
    public StreamRouteResult routeStream(ChatIntent intent, String composed, Long userId,
                                         String sessionId,
                                         List<Map<String, Object>> sessionHits,
                                         TurnCancellation cancellation,
                                         Consumer<String> tokenSink,
                                         BiConsumer<String, String> thinkingSink,
                                         java.util.Map<String, String> resumeSeed,
                                         String clientMessageId) {
        // T-1a：入口设锚定目的地上下文（supervisor 执行器同线程读取→metadata 跨线程传递），finally 清理
        return com.travel.domain.agent.support.DestinationContext.runWith(currentDestination(userId, sessionId, intent, composed), () -> {
        Consumer<String> sink = tokenSink == null ? t -> { } : tokenSink;
        BiConsumer<String, String> think = thinkingSink == null ? (s, m) -> { } : thinkingSink;
        long routeStart = System.currentTimeMillis();
        // CV-C9b：routeHint=DIRECT 改判（SSE 面同 route()）
        final ChatIntent routedIntent = effectiveIntentForEmptyDirect(effectiveIntentForHint(intent));
        StreamRouteResult out;
        IntentRouteHandler handler = handlerOf(routedIntent);
        try {
            out = handler.answerStream(new RouteContext(routedIntent, composed, userId, sessionId,
                    sessionHits, cancellation, sink, think, resumeSeed, clientMessageId));
        } catch (java.util.concurrent.CancellationException e) {
            Thread.currentThread().interrupt();
            throw new TurnInterruptedException("轮次已中断");
        } catch (TurnInterruptedException e) {
            // 中断终止必须向上传递（failTurn + 不落库），不得转为兜底文案
            throw e;
        } catch (Exception e) {
            // M8-9i：模型额度不足必须上抛 40303，不得吞成兜底文案
            // BU-1（E-111 三分）：限流→40301 先于额度判定（同 fallbackOf）
            ModelCircuitExceptionSupport.rethrowIfCircuitOpen(e);
            ModelQuotaExceptionSupport.rethrowIfRateLimited(e);
            ModelQuotaExceptionSupport.rethrowIfQuotaExceeded(e);
            // CS-C2（修订④）：预算超限→40309 上抛（兜底折叠点 rethrow 族末尾，三折叠点齐配）
            ModelQuotaExceptionSupport.rethrowIfBudgetExceeded(e);
            // BW-4b：编码异常=error 帧通道（code/message 原样透传，禁吞成兜底文案；
            // 现网 handler 链内无业务 coded 抛点，实际新增触达=degrade-rerun 门控独占）
            if (e instanceof com.travel.common.exception.BusinessException be) {
                throw be;
            }
            // T-3b：同 route() 的实测类型取证（SSE 兜底路径对齐）
            String diagMsg = String.valueOf(e.getMessage());
            log.warn("[ChatRouting][quota-diag] 兜底前实测异常: class={}, chain={}, msg80={}",
                    e.getClass().getName(), chainPreview(e),
                    diagMsg.length() > 80 ? diagMsg.substring(0, 80) : diagMsg);
            if (com.travel.domain.agent.support.InterruptCauseSupport.isInterrupt(e)) {
                log.info("Agent 流式调用失败（中断因由=用户停止/取消路径，降噪）: {}", String.valueOf(e.getClass().getSimpleName()));
            } else {
                log.error("Agent 流式调用失败", e);
            }
                // W-1a：SSE 兜底路径对齐补记（route() 同款）
                spanCollector.recordError(com.agentic.framework.trace.core.TraceContext.active()
                        ? com.agentic.framework.trace.core.TraceContext.current().requestId : null,
                        "route.stream", diagMsg);
                out = new StreamRouteResult(ResponseTexts.GENERIC_ROUTE_FAILURE, 0, true, false, null, FallbackReason.classify(e).name());
            }
            log.info("[ChatRouting][stream] intent={}, router={}, elapsedMs={}, fallback={}",
                    intent, handler.name(), System.currentTimeMillis() - routeStart, out.fallback());
            return out;
            });
        }
    
        private static void logElapsed(ChatIntent intent, long start, boolean fallback) {
            long elapsed = System.currentTimeMillis() - start;
            log.info("[ChatRouting][stream] intent={}, router={}, elapsedMs={}, fallback={}",
                    intent, "supervisor", elapsed, fallback);
        }
    
        /** T-3b：异常 cause 链前 3 层预览（quota 诊断取证用；reactor 包装形态定位） */
        private static String chainPreview(Throwable e) {
            StringBuilder sb = new StringBuilder(e.getClass().getSimpleName());
            Throwable cur = e.getCause();
            for (int i = 0; i < 3 && cur != null && cur != e; i++) {
                sb.append(" -> ").append(cur.getClass().getSimpleName());
            }
            return sb.toString();
        }
    
        /**
         * T-1a：锚定目的地读取——锚定列表非空时取首锚行程目的地；依赖未装配/无锚定/
         * 读取失败一律返回 null（runWith(null) 等价现状零行为变化）。读取链与
         * ChatService 自动锚定/偏好回写同源（memoryFacade.getAnchors → briefOf）。
         */
        private String currentDestination(Long userId, String sessionId) {
            try {
                if (memoryFacade == null || itineraryBriefPort == null
                        || userId == null || sessionId == null) {
                    return null;
                }
            java.util.List<Long> anchors = memoryFacade.getAnchors(sessionId);
            if (anchors == null || anchors.isEmpty()) {
                return null;
            }
            // CE-C2（D3）消费侧防御：经有效性过滤取第一个有效锚——修复"只看首锚"
            // （首锚已删时次锚升位，全部失效返回 null）
            for (Long anchorId : anchors) {
                if (anchorId == null) {
                    continue;
                }
                var brief = itineraryBriefPort.briefOf(userId, anchorId);
                if (brief.isPresent()) {
                    return brief.get().destination();
                }
            }
            return null;
        } catch (Exception e) {
            log.debug("[ChatRouting] 锚定目的地读取失败（按 null 处理，行为等价现状）: sessionId={}, error={}",
                    sessionId, e.getMessage());
            return null;
        }
    }

    /**
     * BX-1b（F-4）：检索本轮城市优先——PLANNING 轮意图感知改写目的地上下文（路由层
     * ThreadLocal 源头，AttractionFilterAgent 零改动）：
     * ① 本轮显式输入命中 city-aliases 别名∪fact.cities 清单城并集的最长命中
     * （CN-G2b：别名键最长优先——"香格里拉"4 字压同文短城名→规范城映射直返；
     * 同长城名优先=单字别名 contains 碰撞面免疫，"南京三日游"城名压"京"键；
     * 未命中别名→cities 最长匹配 G1 同款，"张家界天门山"→张家界，清单序首中退役）
     * → 用本轮城（同城/跨城皆然，本轮意图优先于锚定）；
     * ② 无清单城且锚定城不在本轮输入 → null 不前缀（清单外城如兰州=诚实空检索，
     * 禁锚定前缀串扰）；其余（REFINE/开关关/锚定城在本轮输入）=锚定现状不变。
     * T-1a 契约原样保留：锚定读取失败/无锚定按 null（新逻辑纯字符串运算不抛）。
     */
    private String currentDestination(Long userId, String sessionId, ChatIntent intent, String composed) {
        String dest = currentDestination(userId, sessionId);
        if (!turnCityPriorityEnabled || intent != ChatIntent.PLANNING) {
            return dest;
        }
        String turnInput = turnExplicitInput(composed);
        // CN-G2b/CX-F7b：别名∪清单城并集最长匹配=单原语（键集不变=各面 ChatWordLists；
        // 归一+blocklist 为新增修复/扩展面，登记）；语义（城≥别名并列取城/别名映射直返）逐字
        String turnCity = com.travel.common.util.CityNames.resolveCity(
                turnInput, chatWordLists.cityAliasMap(),
                chatWordLists.getFact().getCities(), com.travel.common.util.CityNames.blocklist());
        // CY-E2 op b2：目的地来自县级回退时写 trace 属性（值=命中的县级行政区全名；签名 (String,String)）
        if (com.agentic.framework.trace.core.TraceContext.active()) {
            String regionFull = com.travel.common.util.CityNames.lastRegionMatchName();
            if (regionFull != null) {
                com.agentic.framework.trace.core.TraceContext.current()
                        .attribute("destination.region", regionFull);
            }
        }
        if (turnCity != null) {
            return turnCity;
        }
        if (dest != null && (turnInput == null || !turnInput.contains(dest))) {
            return null;
        }
        // CW-F6（#141）：无锚定且本轮无城市时，开关开启则回退到请求偏好段目的地（不改长期画像）
        if (dest == null && preferenceDestinationFallbackEnabled) {
            return extractPreferenceDestination(composed);
        }
        return dest;
    }

    /** CW-F6（#141）：无锚定且本轮无城市时是否回退请求偏好目的地（默认 false=旧行为）。 */
    @org.springframework.beans.factory.annotation.Value("${travel.chat.attraction-search.preference-destination-fallback-enabled:false}")
    private boolean preferenceDestinationFallbackEnabled;

    String resolveDestinationForTest(Long userId, String sessionId, ChatIntent intent, String composed) {
        return currentDestination(userId, sessionId, intent, composed);
    }

    /** CW-F6：从【本轮偏好约束】段提取目的地值（形如 "目的地: 苏州" 或 "目的地：苏州"）。 */
    static String extractPreferenceDestination(String composed) {
        if (composed == null) {
            return null;
        }
        int prefIdx = composed.indexOf(Markers.PREFERENCE_TAGS);
        if (prefIdx < 0) {
            return null;
        }
        int end = composed.indexOf(Markers.CURRENT_QUESTION, prefIdx);
        String section = end > prefIdx ? composed.substring(prefIdx, end) : composed.substring(prefIdx);
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("目的地[:：]\\s*([^\\n，,；;。]+)")
                .matcher(section);
        if (m.find()) {
            String val = m.group(1).trim();
            return val.isEmpty() ? null : val;
        }
        return null;
    }

    /**
     * BX-1b：本轮显式输入提取（M28-11 同契约的 chat-domain 本地形态——【本轮偏好约束】段
     * +【当前问题】尾段（右边界【当前日期】），无标记回退全文；禁反向依赖 planning 的
     * ExplicitInputParser）。必须取本轮段而非组装全文：历史对话段常含锚定城名，直接
     * contains 会把上一轮城市误判为本轮已知城（画像污染同款教训）。
     */
    private static String turnExplicitInput(String composed) {
        if (composed == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        int prefIdx = composed.indexOf(Markers.PREFERENCE_TAGS);
        if (prefIdx >= 0) {
            int end = composed.indexOf("\n【", prefIdx);
            sb.append(composed, prefIdx, end < 0 ? composed.length() : end).append('\n');
        }
        int qIdx = composed.lastIndexOf(Markers.CURRENT_QUESTION);
        if (qIdx >= 0) {
            String tail = composed.substring(qIdx + Markers.CURRENT_QUESTION.length());
            int dateIdx = tail.indexOf(Markers.CURRENT_DATE);
            if (dateIdx >= 0) {
                tail = tail.substring(0, dateIdx);
            }
            sb.append(tail.trim());
        }
        String extracted = sb.toString().trim();
        return extracted.isEmpty() ? composed : extracted;
    }

    /** CJ-B4 收编锚（轮二）：管线统一入口——委托 route 规划面（原方法保持 public 不降级，
     *  编排器翻 true 后降级=CK），composed 读 ctx.composedInput（wither 链 Budget(7)→Routing(8)），
     *  sessionHits 读 ctx.budget 产物，RouteResult 经 withRouteResult 回写（RouteOutcome 族）。
     *  披露：routeStream 流式面（tokenSink/cancellation 参数不入 ctx）留 ChatService 直调，
     *  本面 cancellation 传 null（route javadoc null 兼容 NOOP 语义在位）；流式编排等价=CK。 */
    @Override
    public ChatPipelineContext execute(ChatPipelineContext ctx) {
        ChatRoutingStep.RouteResult out = route(ctx.intent(), ctx.composedInput(), ctx.userId(),
                ctx.sessionId(),
                ctx.budget() == null ? null : ctx.budget().sessionHits(),
                null);
        return ctx.withRouteResult(out);
    }
}
