package com.travel.domain.agent;

import com.agentic.framework.workflow.supervisor.TokenUsageInterceptor;
import com.agentic.framework.workflow.supervisor.SupervisorTraceSupport;
import com.agentic.framework.workflow.supervisor.ReactiveBlockSupport;
import com.agentic.framework.workflow.supervisor.QuotaTripwire;
import com.travel.domain.agent.PlanningHeuristics;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.RunnableConfig;
import com.alibaba.cloud.ai.graph.agent.flow.agent.SupervisorAgent;
import com.agentic.framework.core.guard.CircuitBreaker;
import com.travel.domain.service.support.NodeOutputDegradeFilter;
import com.travel.domain.agent.DestinationContext;
import com.travel.domain.memory.longterm.ProfileToolProvider;
import com.travel.memory.prompt.PromptTemplates;
import com.agentic.framework.stream.service.cancellation.TurnCancellation;
import com.agentic.framework.stream.service.cancellation.TurnInterruptedException;
import com.travel.common.exception.BusinessException;
import com.travel.common.exception.ErrorCode;
import com.agentic.framework.trace.core.TraceContext;
import com.agentic.framework.trace.core.TtftChannel;
import com.agentic.framework.gateway.spi.ModelRoutingContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import com.agentic.framework.async.runner.LlmCallRunner;

/**
 * M6-58/T9 Step4：Supervisor 阻塞整图执行器（executePlanningWithUsage 从
 * TravelSupervisorAgent 迁出）。
 *
 * <p>行为与迁移前逐字节等价：F26 整图 + 硬超时 + 唯一 threadId、F27 拦截器 token
 * 采集、F77/B4-2 整图重试、F66 直答兜底、M6-42 取消链（入口检查/拦截器短路/
 * 等待前后检查/根因解包上抛）、熔断三态降级均原样保留。</p>
 *
 * <p>T-5b 降级注明：阻塞路径<b>不接</b>子代理结果台账捕获——中断时阻塞执行无逐节点
 * 状态访问点，台账为空 → 同键重试回退整图重跑（现状行为，已设计降级）；流式为
 * 默认路径（planning-graph-stream-enabled=true），捕获在 {@link SupervisorStreamExecutor}。</p>
 */
@Slf4j
final class SupervisorGraphExecutor extends AbstractSupervisorExecutor {

    private final CircuitBreaker.Registry circuitBreakerRegistry;
    private final PromptTemplates promptTemplates;
    private final DirectAnswerExecutor directAnswerExecutor;
    private final QuotaTripwire quotaTripwire;
    // M18-1：启发式判定（实例化注入）
    private final PlanningHeuristics planningHeuristics;
    /** BX-1c（F-2）：节点输出降级过滤（TravelSupervisorAgent 构造期传入，E-120 异常文本替换） */
    private final NodeOutputDegradeFilter degradeFilter;
    /** BY-2a3（E-124）：并行派发闸门（travel.chat.supervisor.parallel-dispatch.enabled，默认 false）。 */
    private final boolean parallelDispatchEnabled;

    /** BZ-1：并行预执行单元（闸门开时由 TravelSupervisorAgent 注入；空=纯图内并行回退）。 */
    private volatile List<com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Unit> parallelPreExecutionUnits = List.of();

    /** BZ-1：确定性尾链单元（route→budget 顺序直调；闸门开且预执行产出一键以上时接管图内路由）。 */
    private volatile List<com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Unit> sequentialTailUnits = List.of();

    SupervisorGraphExecutor(TokenUsageInterceptor tokenUsageInterceptor,
                            CircuitBreaker.Registry circuitBreakerRegistry,
                            PromptTemplates promptTemplates,
                            DirectAnswerExecutor directAnswerExecutor,
                            QuotaTripwire quotaTripwire,
                            PlanningHeuristics planningHeuristics,
                            com.agentic.framework.workflow.supervisor.SupervisorTraceSupport traceSupport,
                            NodeOutputDegradeFilter degradeFilter,
                            boolean parallelDispatchEnabled) {
        super(tokenUsageInterceptor, traceSupport); // Z-4d 2/2：预算七件上移基类；BM-3 追溯贯穿
        this.circuitBreakerRegistry = circuitBreakerRegistry;
        this.promptTemplates = promptTemplates;
        this.directAnswerExecutor = directAnswerExecutor;
        this.quotaTripwire = quotaTripwire;
        this.planningHeuristics = planningHeuristics;
        this.degradeFilter = degradeFilter;
        // BY-2a3（E-124）：并行闸门（false=原串行路径逐字节；true 仅审计段实弹对账后开启）
        this.parallelDispatchEnabled = parallelDispatchEnabled;
    }

    /**
     * F27：执行行程规划并返回回答与真实 token 消耗。
     *
     * <p>token 为本次 SupervisorAgent 全部 LLM 调用（路由 + 4 个子 Agent）的
     * {@code totalTokens} 之和，经 {@link TokenUsageInterceptor} 按请求 ID 采集。
     * F64/B2：userId 写入 RunnableConfig.metadata，供画像工具（get_user_profile /
     * save_user_profile）从 ToolContext 读取，不依赖 LLM 传参。</p>
     */
    TravelSupervisorAgent.PlanningResult executePlanningWithUsage(
            SupervisorAgent supervisor, String userInput, Long userId,
            TurnCancellation cancellation) throws Exception {
        log.info("开始执行行程规划: input={}, userId={}", userInput, userId);
        long start = System.currentTimeMillis();
        CompletableFuture<Optional<OverAllState>> future = null;
        // M6-42：阻塞路径取消令牌（null 兼容；入口先检查，取消后不再发起新调用）
        TurnCancellation cancel = cancellation == null ? TurnCancellation.NOOP : cancellation;
        cancel.throwIfCancelled();
        // F89：追溯启用时复用切面生成的 requestId，与 TokenUsageInterceptor 关联
        String requestId = TraceContext.active() ? TraceContext.current().requestId
                : UUID.randomUUID().toString();
        // M7：阻塞整图在独立虚拟线程执行（ThreadLocal 不继承），先在提交线程捕获模型
        String model = ModelRoutingContext.current();
        // M8-9j：可观测性——阻塞图是否收到请求级模型
        if (model != null && !model.isBlank()) {
            log.info("[ModelRoute] 阻塞图请求级模型: requestId={}, model={}", requestId, model);
        } else {
            log.warn("[ModelRoute] 阻塞图请求级模型为空，将使用角色默认 main: requestId={}",
                    requestId);
        }
        // M8-9m：短路作用域优先轮次 key（图流重试复用），缺失回退 requestId（Z-4d 2/2：推导单点化基类）
        String scopeKey = scopeKeyOf(cancel, requestId);
        tokenUsageInterceptor.begin(requestId);
        try {
            // F26 修复：必须执行 SupervisorAgent 整图（多步路由循环），
            // 而不是 supervisor.getMainAgent().call()——那只是路由 Agent，
            // 只会返回下一步子 Agent 名单（如 ["preference_analysis"]）。
            // graph.invoke 为阻塞调用且无超时参数，用 CompletableFuture 提供硬性时间边界。
            // F51：每次调用使用唯一 threadId，父图 checkpoint 按调用隔离。
            // 否则父图默认 MemorySaver + 默认 threadId 会跨调用复用子 Agent 输出
            // （TC-10 第三次只跑 preference_analysis、直接沿用上一轮 attractions/routePlan/
            // budgetEstimate，回答陈旧且与上轮完全相同）。多轮上下文由 Phase A 显式历史注入承担。
            RunnableConfig.Builder configBuilder = RunnableConfig.builder()
                    .threadId("rag_" + requestId)
                    .addMetadata(TokenUsageInterceptor.requestIdKey(), requestId);
            ReactiveBlockSupport.addCancellationMetadata(configBuilder, cancel);
            // F64/B2：聊天链画像工具 userId 透传（metadata → ToolContext）
            if (userId != null) {
                configBuilder.addMetadata(ProfileToolProvider.USER_ID_METADATA_KEY, userId);
            }
            // T-1：锚定目的地经 metadata 跨线程传递（调用线程读 DestinationContext，E-48 合规）
            String destination = DestinationContext.routed();
            if (destination != null && !destination.isBlank()) {
                configBuilder.addMetadata(DestinationContext.DESTINATION_METADATA_KEY, destination);
            }
            RunnableConfig config = configBuilder.build();
            // M6-42：等待前检查（取消后不再等待结果）——检查与 wallSeconds 计算前移至提交前，取消轮不建任务
            cancel.throwIfCancelled();
            String budgetIntent = TraceContext.active() ? TraceContext.current().budgetIntent : null;
            long wallSeconds = com.travel.domain.config.ChatBudgetPresets.clampWallSeconds(
                    budgetIntent, TravelSupervisorAgent.MAX_EXECUTION_SECONDS);
            future = LlmCallRunner.supplyWithTimeout("chatdomain-supervisorgraph-invoke",
                    TravelSupervisorAgent.SUPERVISOR_EXECUTOR, wallSeconds, TimeUnit.SECONDS,
                    () -> circuitBreakerRegistry.of("supervisor").call("supervisor",
                            () -> ModelRoutingContext.runWith(model,
                                    () -> invokeSupervisorSafely(supervisor, userInput, config))));
            OverAllState finalState = future.get()
                    .orElseThrow(() -> new IllegalStateException("Supervisor 未返回最终状态"));
            // M6-42：等待期间发生取消 → 立即终止，不进入重试/直答/落库
            cancel.throwIfCancelled();
            // V-1：JSON 阻塞路径 TTFT——阻塞 invoke 只返回一次，整图耗时≈首 token 等价
            // （保守上界非真实首 token，口径见 recordBlockingTtft javadoc）；置于取消
            // 检查之后，取消轮不落 TTFT
            recordBlockingTtft(traceSupport, start, requestId);
            String result = SupervisorResponseSupport.buildFinalResponse(finalState, degradeFilter::filter);
            long[] mainUsage = tokenUsageInterceptor.peek(requestId);
            long totalTokens = tokenUsageInterceptor.endAndGet(requestId);
            turnTokenSpend.merge(scopeKey, totalTokens, Long::sum); // W-2b：轮已耗累计入台账
            traceSupport.applyTraceTokens(mainUsage);
            // F77/B4-2：路由截断/非 JSON 防护——四键全空且路由 FINISH、且疑似规划类请求时，
            // 用新 requestId 重试一次整图（F63 "playplay" 类问题：解析失败被框架当 FINISH，
            // 预算/规划被跳过）；仍空才走 F66 直答兜底。
            // F85：回顾类请求（"上次/之前安排了哪些景点"）是合法 FINISH，跳过整图重试直接直答，
            // 避免白耗一次完整图执行（F82 两档之外的第三类，见 F85 3.5 边界说明）。
            if (!SupervisorResponseSupport.hasSectionOutput(finalState)
                    && planningHeuristics.looksLikePlanningRequest(userInput)
                    && !planningHeuristics.isRecallQuery(userInput)) {
                // M6-42：整图重试前检查取消
                cancel.throwIfCancelled();
                // W-2b：重试轮跨轮累计守卫——轮总预算跨重试共享；超限走 ChatService:797 同款 40303
                enforceRetryTurnBudget(scopeKey, requestId);
                String retryRequestId = UUID.randomUUID().toString();
                tokenUsageInterceptor.begin(retryRequestId);
                RunnableConfig.Builder retryBuilder = RunnableConfig.builder()
                        .threadId("rag_" + retryRequestId)
                        .addMetadata(TokenUsageInterceptor.requestIdKey(), retryRequestId);
                ReactiveBlockSupport.addCancellationMetadata(retryBuilder, cancel);
                if (userId != null) {
                    retryBuilder.addMetadata(ProfileToolProvider.USER_ID_METADATA_KEY, userId);
                }
                String retryDestination = DestinationContext.routed();
                if (retryDestination != null && !retryDestination.isBlank()) {
                    retryBuilder.addMetadata(DestinationContext.DESTINATION_METADATA_KEY,
                            retryDestination);
                }
                try {
                    CompletableFuture<Optional<OverAllState>> retryFuture = LlmCallRunner.supplyWithTimeout(
                            "chatdomain-supervisorgraph-retry",
                            TravelSupervisorAgent.SUPERVISOR_EXECUTOR, wallSeconds, TimeUnit.SECONDS,
                            () -> circuitBreakerRegistry.of("supervisor").call("supervisor",
                                    () -> ModelRoutingContext.runWith(model,
                                            () -> invokeSupervisorSafely(
                                                    supervisor, userInput, retryBuilder.build()))));
                    cancel.throwIfCancelled();
                    Optional<OverAllState> retried = retryFuture.get();
                    cancel.throwIfCancelled();
                    if (retried.isPresent() && SupervisorResponseSupport.hasSectionOutput(retried.get())) {
                        finalState = retried.get();
                        result = SupervisorResponseSupport.buildFinalResponse(finalState, degradeFilter::filter);
                        long[] retryUsage = tokenUsageInterceptor.peek(retryRequestId);
                        long retryTokens = tokenUsageInterceptor.endAndGet(retryRequestId);
                        totalTokens += retryTokens;
                        turnTokenSpend.merge(scopeKey, retryTokens, Long::sum); // W-2b：重试增量入台账（防累计值双计）
                        traceSupport.applyTraceTokens(retryUsage);
                        log.info("路由重试成功: 重新生成规划, resultLength={}, tokens累计={}",
                                result != null ? result.length() : 0, totalTokens);
                    } else {
                        tokenUsageInterceptor.endAndGet(retryRequestId);
                        log.warn("路由重试仍未产生子 Agent 输出，保留原结果");
                    }
                } catch (TurnInterruptedException e) {
                    tokenUsageInterceptor.endAndGet(retryRequestId);
                    throw e;
                } catch (Exception e) {
                    tokenUsageInterceptor.endAndGet(retryRequestId);
                    log.warn("路由重试失败，保留原结果: {}", e.getMessage());
                }
            }
            // F66：非规划类问题（画像查询/闲聊等）路由直接 FINISH 且无子 Agent 输出时，
            // 用主模型基于组合输入直答，避免返回兜底"抱歉，未能生成行程规划"。
            // （20:18 实测"我的旅行画像里有什么？"→ supervisor_next=[FINISH]，preference/attractions
            //  /routePlan/budgetEstimate 全为 0，B2 画像问答不可达。）
            if (!SupervisorResponseSupport.hasSectionOutput(finalState)) {
                try {
                    // M6-42：直答兜底前检查取消（不再发起新的 LLM 调用）
                    cancel.throwIfCancelled();
                    // F85：直答兜底从裸输入升级为"system 指令 + 输入"双消息——
                    // 回顾类用回顾专用指令（不得编造景点），其余用覆盖优先级指令
                    // （会话 feedback/最新确认 > constraint > 画像）。
                    String system;
                    if (planningHeuristics.isRecallQuery(userInput)) {
                        system = promptTemplates.directRecallSystem();
                    } else {
                        system = promptTemplates.directAnswerSystem();
                    }
                    ChatResponse direct = directAnswerExecutor.callDirect(system, userInput, false);
                    String text = direct.getResult() != null && direct.getResult().getOutput() != null
                            ? direct.getResult().getOutput().getText() : null;
                    if (text != null && !text.isBlank()) {
                        result = text.trim();
                        if (direct.getMetadata() != null && direct.getMetadata().getUsage() != null) {
                            Usage u = direct.getMetadata().getUsage();
                            totalTokens += u.getTotalTokens() != null ? u.getTotalTokens() : 0;
                            traceSupport.applyTraceTokens(new long[]{
                                    u.getPromptTokens() != null ? u.getPromptTokens() : 0,
                                    u.getCompletionTokens() != null ? u.getCompletionTokens() : 0,
                                    u.getTotalTokens() != null ? u.getTotalTokens() : 0});
                        }
                        log.info("非规划类问题直答兜底: inputLength={}, answerLength={}",
                                userInput.length(), result.length());
                    }
                } catch (TurnInterruptedException e) {
                    // M6-42：中断终止必须上抛，不得被直答兜底吞掉
                    throw e;
                } catch (Exception e) {
                    log.warn("非规划类问题直答兜底失败，保留原结果: {}", e.getMessage());
                }
            }
            long cost = System.currentTimeMillis() - start;
            log.info("行程规划完成, 耗时={}ms, 结果长度={}, supervisor_next={}, "
                            + "输出: preference={}, attractions={}, routePlan={}, budgetEstimate={}, tokens={}",
                    cost, result != null ? result.length() : 0,
                    finalState.value("supervisor_next").orElse("N/A"),
                    SupervisorResponseSupport.textLen(finalState, "preference"),
                    SupervisorResponseSupport.textLen(finalState, "attractions"),
                    SupervisorResponseSupport.textLen(finalState, "routePlan"),
                    SupervisorResponseSupport.textLen(finalState, "budgetEstimate"),
                    totalTokens);
            traceSupport.applyTracePath(finalState);
            // M8-9：最终 state 的 routePlan JSON 随结果返回（供会话知识 itinerary_day 切片写入）
            String routePlanJson = SupervisorResponseSupport.toText(finalState.value("routePlan"));
            // M20-1：outputKey 为空时从 messages 抢救（并行派发合并失败场景），保证 REFINE 建版不丢
            if (routePlanJson == null || routePlanJson.isBlank()) {
                String salvaged = SupervisorResponseSupport.salvageRoutePlan(finalState);
                if (salvaged != null) {
                    log.warn("[Supervisor] routePlan outputKey 为空，已从 messages 抢救回退（长度={}）", salvaged.length());
                    routePlanJson = salvaged;
                }
            }
            String budgetJson = SupervisorResponseSupport.toText(
                    finalState.value("budgetEstimate"));
            return new TravelSupervisorAgent.PlanningResult(
                    result, totalTokens, routePlanJson, budgetJson);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            // M6-42：拦截器取消短路抛出的 TurnInterruptedException 可能被图执行器
            // 包装多层，先根因解包并原样上抛（中断不落库、不转兜底）
            if (ReactiveBlockSupport.findRootCause(cause) instanceof TurnInterruptedException tie) {
                throw tie;
            }
            if (cause instanceof TimeoutException) {
                if (future != null) {
                    future.cancel(true);
                }
                log.error("行程规划超时（超过 {} 秒）", TravelSupervisorAgent.MAX_EXECUTION_SECONDS);
                throw new IllegalStateException(
                        "行程规划超时（超过 " + TravelSupervisorAgent.MAX_EXECUTION_SECONDS + " 秒），请稍后重试", e);
            }
            if (cause instanceof RuntimeException re) {
                if (cause instanceof CircuitBreaker.CircuitOpenException) {
                    log.warn("[CircuitBreaker] 熔断中，拒绝执行: {}", cause.getMessage());
                    throw new IllegalStateException("服务繁忙，请稍后重试", cause);
                }
                throw re;
            }
            throw new IllegalStateException("行程规划执行失败", cause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (future != null) {
                future.cancel(true);
            }
            throw new IllegalStateException("行程规划被中断", e);
        } finally {
            tokenUsageInterceptor.endAndGet(requestId);
            // M8-9m：请求结束清理额度短路状态（与 token 采集 endAndGet 对称）
            quotaTripwire.clear(scopeKey);
            turnTokenSpend.remove(scopeKey); // W-2b：轮终态清台账（防跨轮泄漏）
        }
    }

    /**
     * V-1：JSON 阻塞路径 TTFT 双写（trace holder + TtftChannel，与流式路径 U-1b
     * 双源写同构：applyTraceTtft holder 写 + TtftChannel.record putIfAbsent first-wins）。
     *
     * <p>口径注明：阻塞调用整个图只返回一次，该值=整图耗时≈首 token 的<b>保守上界</b>
     * 而非真实首 token（窄口径在流式路径 {@link SupervisorStreamExecutor} 双源
     * resolveTtft）；整图重试/直答兜底发生在打点之后，不回改此值（first-wins 语义）。</p>
     */
    static void recordBlockingTtft(com.agentic.framework.workflow.supervisor.SupervisorTraceSupport traceSupport,
                                   long start, String requestId) {
        long ttft = System.currentTimeMillis() - start;
        traceSupport.applyTraceTtft(ttft);
        TtftChannel.record(requestId, ttft);
    }

    /**
     * 包装 {@code supervisor.invoke}：{@code GraphRunnerException} 为受检异常，
     * 无法直接在 CompletableFuture.supplyAsync 的 lambda 中抛出，统一转为
     * RuntimeException，由 executePlanning 的 ExecutionException 分支解包处理。
     */
    private Optional<OverAllState> invokeSupervisorSafely(
            SupervisorAgent supervisor, String userInput, RunnableConfig config) {
        try {
            // BY-2a3（E-124）：并行闸门分支——gate false=原路径逐字节（R4-5：仅阻塞执行器接线，
            // 流式执行器 SupervisorStreamExecutor 在 G-1 键 false=死路径不接线，流式启用属未来批边界）
            if (parallelDispatchEnabled) {
                return invokeParallel(supervisor, userInput, config);
            }
            return supervisor.invoke(userInput, config);
        } catch (Exception e) {
            throw new RuntimeException("Supervisor 执行失败", e);
        }
    }

    /**
     * BY-2a3（A-2/R2-1/R5-1）：并行轮接线——复刻 Agent.invoke(String,config) 内部三步：
     * ①buildMessageInput 等价（messages=[UserMessage]+input=原文）；②getAndCompileGraph
     * （public synchronized，复用自持编译图=checkpoint 保真）；③buildNonStreamConfig 复刻
     * （_stream_=false + _AGENT_=name——applyExecutorConfig 为 protected 不可直调，宿主
     * ReactAgent 未设 executor=该方法空操作，语义等价披露）。与串行路径唯一差异=
     * initialState 携带五键合并策略（R5-2：snapShot 拷贝 keyStrategies 传播至并行分支）。
     */
    private Optional<OverAllState> invokeParallel(
            SupervisorAgent supervisor, String userInput, RunnableConfig config) throws Exception {
        // BZ-1 终版：vendor supervisor 图的消息路由对预填充产物不可靠（M20-2 三形态实弹：
        // 图内并行=状态损坏；消息注入后主代理 LLM 或盲重派或早 FINISH——LLM 判断非确定）。
        // 确定性接管：预执行对（并行）→ 缺员串行补跑 → 尾链 route→budget 顺序直调 →
        // 四键全量终态交回（后续响应组装/落库/trace/兜底链零改动）。
        List<com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Unit> pair =
                parallelPreExecutionUnits;
        if (pair.isEmpty()) {
            return invokeVendorGraph(supervisor, userInput, config);
        }
        com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Outcome pre =
                com.agentic.framework.workflow.supervisor.ParallelPreExecutor.run(pair, userInput, config);
        java.util.Map<String, Object> outputs = new java.util.LinkedHashMap<>(pre.values());
        StringBuilder sections = new StringBuilder(userInput);
        // 缺员补跑（单单元串行）：预执行单侧失败时该节点回到串行直调（零整批失败）
        for (com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Unit unit : pair) {
            if (outputs.containsKey(unit.outputKey())) {
                continue;
            }
            com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Outcome single =
                    com.agentic.framework.workflow.supervisor.ParallelPreExecutor.run(
                            List.of(unit), userInput, config);
            outputs.putAll(single.values());
        }
        if (outputs.isEmpty()) {
            return invokeVendorGraph(supervisor, userInput, config);
        }
        sections.append(buildContextSections(outputs, pair));
        // 尾链顺序直调（每步以上游产物增强上下文；单步失败=该键缺席，下游继续）
        for (com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Unit unit : sequentialTailUnits) {
            com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Outcome step =
                    com.agentic.framework.workflow.supervisor.ParallelPreExecutor.run(
                            List.of(unit), sections.toString(), config);
            if (!step.values().isEmpty()) {
                outputs.putAll(step.values());
                sections.append(buildContextSections(step.values(), List.of(unit)));
            }
        }
        OverAllState state = buildParallelInitialState(userInput);
        state.updateState(outputs);
        log.info("[ParallelPipeline] deterministic four-node complete: keys={}", outputs.keySet());
        return Optional.of(state);
    }

    /** BZ-1：vendor 整图直调（预执行不可行时的完全回退=BY-2a3 原路径）。 */
    private Optional<OverAllState> invokeVendorGraph(
            SupervisorAgent supervisor, String userInput, RunnableConfig config) throws Exception {
        OverAllState state = buildParallelInitialState(userInput);
        RunnableConfig.Builder builder = config == null
                ? RunnableConfig.builder()
                : RunnableConfig.builder(config);
        builder.addMetadata("_stream_", false).addMetadata("_AGENT_", supervisor.name());
        return supervisor.getAndCompileGraph().invoke(state, builder.build());
    }

    /** BZ-1：上游产物→下游输入增强段（节标题与 SupervisorResponseSupport 四段一致）。 */
    private static String buildContextSections(
            java.util.Map<String, Object> outputs,
            List<com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Unit> units) {
        StringBuilder sb = new StringBuilder();
        for (com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Unit unit : units) {
            Object value = outputs.get(unit.outputKey());
            if (value instanceof String text && !text.isBlank()) {
                sb.append("\\n\\n【").append(sectionTitle(unit.outputKey())).append("】\\n")
                        .append(text);
            }
        }
        return sb.toString();
    }

    private static String sectionTitle(String outputKey) {
        return switch (outputKey) {
            case "preference" -> "偏好分析";
            case "attractions" -> "推荐景点";
            case "routePlan" -> "每日行程";
            case "budgetEstimate" -> "预算估算";
            default -> outputKey;
        };
    }

    /**
     * BY-2a3：并行 initialState 五键合并策略注册（messages=APPEND；
     * preference/attractions/routePlan/budgetEstimate=REPLACE——键面=四节点 outputKey()
     * 契约实测名）。包内可见=注册断言单测直验面（keyStrategies() 访问器）。
     */
    OverAllState buildParallelInitialState(String userInput) {
        // BZ-1 根因修正：vendor OverAllState.input() 不写 data 面（javap 实证：仅策略键
        // 过滤回路），初始 messages 须经 updateState 落 data——否则主代理消息视图缺用户
        // 问题（仅注入的两条 AssistantMessage），路由行为失稳（实弹二轮 preference 16 次
        // 盲重派即此态）。策略先注册后更新：messages APPEND 自始生效。
        OverAllState state = new OverAllState();
        state.registerKeyAndStrategy("messages", com.alibaba.cloud.ai.graph.KeyStrategy.APPEND)
             .registerKeyAndStrategy("preference", com.alibaba.cloud.ai.graph.KeyStrategy.REPLACE)
             .registerKeyAndStrategy("attractions", com.alibaba.cloud.ai.graph.KeyStrategy.REPLACE)
             .registerKeyAndStrategy("routePlan", com.alibaba.cloud.ai.graph.KeyStrategy.REPLACE)
             .registerKeyAndStrategy("budgetEstimate", com.alibaba.cloud.ai.graph.KeyStrategy.REPLACE);
        state.updateState(Map.of(
                "messages", List.of(new org.springframework.ai.chat.messages.UserMessage(userInput)),
                "input", userInput));
        return state;
    }
    /** BZ-1：并行预执行单元注入（构造后 setter，形态沿 setBudgetPresets 父类先例；本类包内可见）。 */
    void setParallelPreExecutionUnits(
            List<com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Unit> units) {
        this.parallelPreExecutionUnits = List.copyOf(units);
    }

    /** BZ-1：尾链单元注入（route_arrangement → budget_estimation 顺序）。 */
    void setSequentialTailUnits(
            List<com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Unit> units) {
        this.sequentialTailUnits = List.copyOf(units);
    }

}
