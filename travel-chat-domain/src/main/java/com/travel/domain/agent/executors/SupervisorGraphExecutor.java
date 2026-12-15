package com.travel.domain.agent.executors;
import com.travel.domain.agent.executors.SupervisorStreamExecutor;
import com.travel.domain.agent.executors.AbstractSupervisorExecutor;
import com.travel.domain.agent.executors.DirectAnswerExecutor;
import com.travel.domain.agent.executors.StreamRouteSupport;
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

import com.agentic.framework.workflow.supervisor.TokenUsageInterceptor;
import com.agentic.framework.workflow.supervisor.SupervisorTraceSupport;
import com.agentic.framework.workflow.supervisor.ReactiveBlockSupport;
import com.agentic.framework.workflow.supervisor.QuotaTripwire;
import com.agentic.framework.workflow.supervisor.ModelRouteInterceptor;
import com.travel.domain.agent.support.PlanningHeuristics;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.RunnableConfig;
import com.alibaba.cloud.ai.graph.agent.flow.agent.SupervisorAgent;
import com.agentic.framework.core.guard.CircuitBreaker;
import com.travel.domain.service.support.NodeOutputDegradeFilter;
import com.travel.domain.agent.support.DestinationContext;
import com.travel.domain.memory.longterm.ProfileToolProvider;
import com.travel.memory.prompt.PromptTemplates;
import com.agentic.framework.stream.cancellation.TurnCancellation;
import com.agentic.framework.stream.cancellation.TurnInterruptedException;
import com.travel.common.exception.BusinessException;
import com.travel.common.exception.ErrorCode;
import com.agentic.framework.trace.core.TraceContext;
import com.agentic.framework.trace.core.TtftChannel;
import com.agentic.framework.core.context.ModelRoutingContext;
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
import com.agentic.framework.core.exec.LlmCallRunner;
import com.agentic.framework.core.observe.DegradationRecorder;

/**
 * M6-58/T9 Step4：Supervisor 阻塞整图执行器（executePlanningWithUsage 从
 * TravelSupervisorAgent 迁出）。
 *
 * <p>行为与迁移前逐字节等价：F26 整图 + 硬超时 + 唯一 threadId、F27 拦截器 token
 * 采集、F77/B4-2 整图重试、F66 直答兜底、M6-42 取消链（入口检查/拦截器短路/
 * 等待前后检查/根因解包上抛）、熔断三态降级均原样保留。</p>
 *
 * <p>T-5b 降级注明：阻塞路径<b>不接</b>子代理结果台账捕获——中断时阻塞执行无逐节点
 * 状态访问点，台账为空 → 同键重试回退整图重跑（现状行为，已设计降级）。CO-E4 注释订正
 * （supersede 原"流式为默认路径（enabled=true）"错报）：流式=planning-graph-stream 键控，
 * CR-A9（2026-11-21 裁决①）committed 已翻 true=流式并行管线为现役路径（A8 确定性相已接），
 * 捕获在 {@link SupervisorStreamExecutor}（回滚键 false=阻塞默认路径字节等价，见 yml 键注释）。</p>
 */
@Slf4j
public final class SupervisorGraphExecutor extends AbstractSupervisorExecutor {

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

    /** CI-E3：workflow 组合面三新语义键（optional 注入=null 直通=两键关=字节等价，MR-D2 先例）。 */
    private volatile com.agentic.framework.workflow.config.AgenticWorkflowProperties workflowProperties;

    /** CV-A8a（#71）：请求域载体——本轮台账绑定/组合面 ctx 随参数逐帧传递，替代三共享
     *  字段（并发请求不再互踩：先种子后无种子、交错取消均按本请求 scope 作用）。 */
    public static final class TurnScope {
        private volatile com.travel.domain.memory.ResumeBinding resumeBinding;
        private volatile com.travel.domain.memory.SupervisorResultLedger ledger;
        private volatile com.agentic.framework.workflow.supervisor.task.TaskCtx compositeCtx;

        /** CV-A8a：调用方铸造（binding/ledger 为输入面；compositeCtx 由 invokeParallel 填充） */
        public TurnScope(com.travel.domain.memory.ResumeBinding resumeBinding,
                         com.travel.domain.memory.SupervisorResultLedger ledger) {
            this.resumeBinding = resumeBinding;
            this.ledger = ledger;
        }

        /** 旧签名委托面（空输入面=fresh cleared state） */
        public TurnScope() {
        }

        public com.travel.domain.memory.ResumeBinding resumeBinding() {
            return resumeBinding;
        }

        public com.travel.domain.memory.SupervisorResultLedger ledger() {
            return ledger;
        }

        public com.agentic.framework.workflow.supervisor.task.TaskCtx compositeCtx() {
            return compositeCtx;
        }

        public void setCompositeCtx(com.agentic.framework.workflow.supervisor.task.TaskCtx ctx) {
            this.compositeCtx = ctx;
        }

        /** 轮终清组合面 ctx（绑定/ledger 为输入面，随 scope 对象弃置自然消亡） */
        public void clearComposite() {
            compositeCtx = null;
        }
    }

    /** BZ-1：并行预执行单元（闸门开时由 TravelSupervisorAgent 注入；空=纯图内并行回退）。 */
    private volatile List<com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Unit> parallelPreExecutionUnits = List.of();

    /** BZ-1：确定性尾链单元（route→budget 顺序直调；闸门开且预执行产出一键以上时接管图内路由）。 */
    private volatile List<com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Unit> sequentialTailUnits = List.of();

    /** CY-F3 G-7：用户输入围栏开关（缺省 true=safe-by-default，与 TravelSupervisorAgent 缺省一致）。 */
    private boolean userFenceEnabled = true;

    /** CY-F3 G-7：围栏开关 setter（回滚面=false=原文直传=改动前行为）。 */
    public void setUserFenceEnabled(boolean userFenceEnabled) {
        this.userFenceEnabled = userFenceEnabled;
    }

    /** CY-F3 G-7：入口围栏包装（厂商回退/厂商整图/并行预执行三入口；启发式判定仍用原文）。 */
    private String fencedInput(String s) {
        return userFenceEnabled ? com.agentic.framework.core.content.UserFence.wrap(true, s) : s;
    }

    public SupervisorGraphExecutor(TokenUsageInterceptor tokenUsageInterceptor,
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

    /** CI-E3：组合面三新语义键注入（optional；null=两键关=字节等价）。 */
    public void setWorkflowProperties(com.agentic.framework.workflow.config.AgenticWorkflowProperties props) {
        this.workflowProperties = props;
    }

    /** CI-E3：cancel-on-interrupt=true 时于 TurnCancellation 检查点调——检出中断即对组合面
     * 注册的单元 future 全量 cancel(true)（TaskCtx.cancelAll 同义面；修"取消断链=单元烧到墙钟"）。
     *  CJ-B1：内联取消循环收敛为 ctx.cancelAll() 唯一入口（取消语义单源）。 */
    private void cancelActiveComposites(TurnCancellation cancel, TurnScope scope) {
        if (workflowProperties != null && workflowProperties.getTask().isCancelOnInterrupt()
                && cancel != null && cancel.isCancelled()) {
            com.agentic.framework.workflow.supervisor.task.TaskCtx ctx = scope.compositeCtx();
            if (ctx != null) {
                ctx.cancelAll();
            }
        }
    }

    /**
     * F27：执行行程规划并返回回答与真实 token 消耗。
     *
     * <p>token 为本次 SupervisorAgent 全部 LLM 调用（路由 + 4 个子 Agent）的
     * {@code totalTokens} 之和，经 {@link TokenUsageInterceptor} 按请求 ID 采集。
     * F64/B2：userId 写入 RunnableConfig.metadata，供画像工具（get_user_profile /
     * save_user_profile）从 ToolContext 读取，不依赖 LLM 传参。</p>
     */
    /** CR-A1：noop sink 共享单例——旧重载委托面与阻塞路由分支共用；发射点以引用相等跳过构造（热路径零分配）。 */
    public static final java.util.function.BiConsumer<String, String> NOOP_SINK = (s, m) -> { };

    /** 旧签名保留（调用点零改动）——委托 thinkingSink 通道重载传 NOOP（字节等价）。 */
    public TravelSupervisorAgent.PlanningResult executePlanningWithUsage(
            SupervisorAgent supervisor, String userInput, Long userId,
            TurnCancellation cancellation) throws Exception {
        return executePlanningWithUsage(supervisor, userInput, userId, cancellation, NOOP_SINK,
                new TurnScope());
    }

    /**
     * CR-A1：thinkingSink 阻塞链路贯通——编排段发射 thinking 事件（E-182 禁在工作线程发射：
     * 发射点全在本编排线程，不进并行单元 worker）。新重载 public（A8 流式复用同一入口，E-185）。
     */
    public TravelSupervisorAgent.PlanningResult executePlanningWithUsage(
            SupervisorAgent supervisor, String userInput, Long userId,
            TurnCancellation cancellation,
            java.util.function.BiConsumer<String, String> thinkingSink) throws Exception {
        return executePlanningWithUsage(supervisor, userInput, userId, cancellation, thinkingSink,
                new TurnScope());
    }

    /** CV-A8a（#71）：请求域 scope 全参形态——台账绑定/组合面 ctx 经参数走（替代共享字段）。 */
    public TravelSupervisorAgent.PlanningResult executePlanningWithUsage(
            SupervisorAgent supervisor, String userInput, Long userId,
            TurnCancellation cancellation,
            java.util.function.BiConsumer<String, String> thinkingSink,
            TurnScope scope) throws Exception {
        java.util.function.BiConsumer<String, String> sink = thinkingSink == null ? NOOP_SINK : thinkingSink;
        log.info("开始执行行程规划: input={}, userId={}", com.travel.common.util.LogHash.of(userInput), userId);   // CX-B6（S-15）：原文收敛 len/hash
        long start = System.currentTimeMillis();
        CompletableFuture<Optional<OverAllState>> future = null;
        // M6-42：阻塞路径取消令牌（null 兼容；入口先检查，取消后不再发起新调用）
        TurnCancellation cancel = cancellation == null ? TurnCancellation.NOOP : cancellation;
        cancelActiveComposites(cancel, scope);  // CI-E3：中断检出即断链（组合面单元 future 全量 cancel(true)）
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
            // CX-B3：请求级缺省=常态路径，原 WARN 降噪为 DEBUG
            log.debug("[ModelRoute] 阻塞图请求级模型为空，将使用角色默认 main: requestId={}",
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
            // CY 事故修复（2026-12-15）：阻塞图此前从不写 token 门（只夹了墙钟）——单次请求用量门与图流同律始终装入
            armPerRequestCaps(configBuilder);
            // F64/B2：聊天链画像工具 userId 透传（metadata → ToolContext）
            if (userId != null) {
                configBuilder.addMetadata(ProfileToolProvider.USER_ID_METADATA_KEY, userId);
            }
            // T-1：锚定目的地经 metadata 跨线程传递（调用线程读 DestinationContext，E-48 合规）
            String destination = com.travel.domain.agent.support.DestinationContext.routed();
            if (destination != null && !destination.isBlank()) {
                configBuilder.addMetadata(com.travel.domain.agent.support.DestinationContext.DESTINATION_METADATA_KEY, destination);
            }
            // BZ-2a：阻塞图与图流对齐——请求级模型经 metadata 传播（并行子单元 config 拷贝继承，
            // ModelRouteInterceptor 据此在模型调用线程恢复 ModelRoutingContext）
            if (model != null && !model.isBlank()) {
                configBuilder.addMetadata(ModelRouteInterceptor.modelKey(), model);
            }
            RunnableConfig config = configBuilder.build();
            // M6-42：等待前检查（取消后不再等待结果）——检查与 wallSeconds 计算前移至提交前，取消轮不建任务
            cancelActiveComposites(cancel, scope);  // CI-E3：中断检出即断链（组合面单元 future 全量 cancel(true)）
            cancel.throwIfCancelled();
            String budgetIntent = TraceContext.active() ? TraceContext.current().budgetIntent : null;
            // CJ-D5：静态助手退役→实例注入面（com.travel.domain.agent.executors.AbstractSupervisorExecutor.budgetPresets，yml 覆盖生效）
            long wallSeconds = budgetPresets.clampWallSeconds(
                    budgetIntent, TravelSupervisorAgent.MAX_EXECUTION_SECONDS);
            // BZ-audit2：墙钟截止贯穿并行管线（预算重试墙感知守卫；PLANNING 档墙实测 45s）
            final long deadlineMs = System.currentTimeMillis() + wallSeconds * 1000L;
            future = LlmCallRunner.supplyWithTimeout("chatdomain-supervisorgraph-invoke",
                    TravelSupervisorAgent.SUPERVISOR_EXECUTOR, wallSeconds, TimeUnit.SECONDS,
                    () -> circuitBreakerRegistry.of("supervisor").call("supervisor",
                    () -> ModelRoutingContext.runWith(model,
                            () -> invokeSupervisorSafely(supervisor, userInput, config, deadlineMs, cancel, sink, scope)),
                            e -> !com.travel.domain.agent.guard.CircuitExemptions.exemptFromCircuit(e)));
            OverAllState finalState = future.get()
                    .orElseThrow(() -> new IllegalStateException("Supervisor 未返回最终状态"));
            // 出行风格不臆测守卫（画像没有、用户没说 → 置空），先于渲染与落库
            guardPreferenceStyle(finalState, userInput);
            // M6-42：等待期间发生取消 → 立即终止，不进入重试/直答/落库
            cancelActiveComposites(cancel, scope);  // CI-E3：中断检出即断链（组合面单元 future 全量 cancel(true)）
            cancel.throwIfCancelled();
            // V-1：JSON 阻塞路径 TTFT——阻塞 invoke 只返回一次，整图耗时≈首 token 等价
            // （保守上界非真实首 token，口径见 recordBlockingTtft javadoc）；置于取消
            // 检查之后，取消轮不落 TTFT
            recordBlockingTtft(traceSupport, start, requestId);
            String result = com.travel.domain.agent.render.SupervisorResponseSupport.buildFinalResponse(finalState, degradeFilter::filter);
            long[] mainUsage = tokenUsageInterceptor.peek(requestId);
            long mainCalls = tokenUsageInterceptor.peekCalls(requestId);
            long totalTokens = tokenUsageInterceptor.endAndGet(requestId);
            turnTokenSpend.merge(scopeKey, totalTokens, Long::sum); // W-2b：轮已耗累计入台账
            traceSupport.applyTraceTokens(mainUsage);
            // CY 事故修复（2026-12-15）：撞上单次请求用量门且没有可用产物——不整图重试、不直答兜底，
            // 直接以 40314 结束（重试=同样的花费再来一遍；阻塞路径与图流同律）
            if (!com.travel.domain.agent.render.SupervisorResponseSupport.hasSectionOutput(finalState)) {
                BusinessException capHit = perRequestCapExceeded(
                        mainUsage == null ? 0L : mainUsage[2], mainCalls);
                if (capHit != null) {
                    log.warn("[SupervisorGraph] 本次阻塞图撞上单次请求用量门，不再重试: requestId={}, scope={}, tokens={}, calls={}",
                            requestId, scopeKey, mainUsage == null ? 0L : mainUsage[2], mainCalls);
                    throw capHit;
                }
            }
            // F77/B4-2：路由截断/非 JSON 防护——四键全空且路由 FINISH、且疑似规划类请求时，
            // 用新 requestId 重试一次整图（F63 "playplay" 类问题：解析失败被框架当 FINISH，
            // 预算/规划被跳过）；仍空才走 F66 直答兜底。
            // F85：回顾类请求（"上次/之前安排了哪些景点"）是合法 FINISH，跳过整图重试直接直答，
            // 避免白耗一次完整图执行（F82 两档之外的第三类，见 F85 3.5 边界说明）。
            if (!com.travel.domain.agent.render.SupervisorResponseSupport.hasSectionOutput(finalState)
                    && planningHeuristics.looksLikePrimaryIntent(userInput)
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
                armPerRequestCaps(retryBuilder); // 重试轮同样装单次请求用量门（新 requestId，计数从零起）
                if (userId != null) {
                    retryBuilder.addMetadata(ProfileToolProvider.USER_ID_METADATA_KEY, userId);
                }
                String retryDestination = com.travel.domain.agent.support.DestinationContext.routed();
                if (retryDestination != null && !retryDestination.isBlank()) {
                    retryBuilder.addMetadata(com.travel.domain.agent.support.DestinationContext.DESTINATION_METADATA_KEY,
                            retryDestination);
                }
                // CY-D7 op2：retry 链路由载体补全（提交线程已捕获的 model 非空时透传）
                if (model != null && !model.isBlank()) {
                    retryBuilder.addMetadata(
                            com.agentic.framework.workflow.supervisor.ModelRouteInterceptor.modelKey(), model);
                }
                try {
                    CompletableFuture<Optional<OverAllState>> retryFuture = LlmCallRunner.supplyWithTimeout(
                            "chatdomain-supervisorgraph-retry",
                            TravelSupervisorAgent.SUPERVISOR_EXECUTOR, wallSeconds, TimeUnit.SECONDS,
                            () -> circuitBreakerRegistry.of("supervisor").call("supervisor",
                                    () -> ModelRoutingContext.runWith(model,
                                            () -> invokeSupervisorSafely(
                                                    supervisor, userInput, retryBuilder.build(), deadlineMs, cancel, sink, scope)),
                                    e -> !com.travel.domain.agent.guard.CircuitExemptions.exemptFromCircuit(e)));
                    cancel.throwIfCancelled();
                    Optional<OverAllState> retried = retryFuture.get();
                    cancel.throwIfCancelled();
                    if (retried.isPresent() && com.travel.domain.agent.render.SupervisorResponseSupport.hasSectionOutput(retried.get())) {
                        finalState = retried.get();
                        result = com.travel.domain.agent.render.SupervisorResponseSupport.buildFinalResponse(finalState, degradeFilter::filter);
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
            if (!com.travel.domain.agent.render.SupervisorResponseSupport.hasSectionOutput(finalState)) {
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
                        DegradationRecorder.shared().record("direct_answer_fallback");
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
                    com.travel.domain.agent.render.SupervisorResponseSupport.textLen(finalState, "preference"),
                    com.travel.domain.agent.render.SupervisorResponseSupport.textLen(finalState, "attractions"),
                    com.travel.domain.agent.render.SupervisorResponseSupport.textLen(finalState, "routePlan"),
                    com.travel.domain.agent.render.SupervisorResponseSupport.textLen(finalState, "budgetEstimate"),
                    totalTokens);
            traceSupport.applyTracePath(finalState);
            // M8-9：最终 state 的 routePlan JSON 随结果返回（供会话知识 itinerary_day 切片写入）
            // BZ-3a（R4-6）：直取+抢救+质量门合一，原 M20-1 同构块收敛为单调用
            String routePlanJson = com.travel.domain.agent.render.SupervisorResponseSupport.resolveRoutePlanJson(finalState);
            String budgetJson = com.travel.domain.agent.render.SupervisorResponseSupport.toText(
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
            // CM-A4：中断重抛（cancel-on-interrupt 键控；键 false=旧路径逐字节等价）——
            // 先断链（组合面单元 future 全量 cancel(true)）再上抛 TIE，禁落普通 ISE 兜底
            if (workflowProperties != null && workflowProperties.getTask().isCancelOnInterrupt()) {
                cancelActiveComposites(cancel, scope);
                throw new TurnInterruptedException("行程规划轮次已中断");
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
    public static void recordBlockingTtft(com.agentic.framework.workflow.supervisor.SupervisorTraceSupport traceSupport,
                                   long start, String requestId) {
        long ttft = System.currentTimeMillis() - start;
        traceSupport.applyTraceTtft(ttft);
        TtftChannel.record(requestId, ttft);
    }

    /**
     * 包装 {@code supervisor.invoke}：{@code GraphRunnerException} 为受检异常，
     * 无法直接在 CompletableFuture.supplyAsync 的 lambda 中抛出，统一转为
     * RuntimeException，由 executePlanning 的 ExecutionException 分支解包处理。
     * CR-A8：本体收敛为 dispatchGraph 薄委托（阻塞公共入口唯一调用点不变=行为字节等价）。
     */
    private Optional<OverAllState> invokeSupervisorSafely(
            SupervisorAgent supervisor, String userInput, RunnableConfig config, long deadlineMs,
            TurnCancellation cancel, java.util.function.BiConsumer<String, String> sink,
            TurnScope scope) {
        return dispatchGraph(supervisor, userInput, config, deadlineMs, cancel, sink, scope);
    }

    /**
     * CR-A8（E-185/修订④）：dispatchGraph 包可见核心——并行闸门三条件（BY-2a3/BZ-2b 判定面）
     * +invokeParallel（sink 透传，A1 发射点在编排段）+vendor 串行图回退。
     * <p>E-185 同源律：阻塞公共入口与流式确定性优先相共用本核心=复用同一管线禁复制。
     * 计量（tokenUsageInterceptor.begin/endAndGet、turnTokenSpend.merge）与整图 F77 重试
     * <b>不在此</b>（三件留在各调用方原位=修订④双计防线）；resume seed 经既有字段通路
     * （setResultLedger，阻塞面同构）。</p>
     */
    Optional<OverAllState> dispatchGraph(
            SupervisorAgent supervisor, String userInput, RunnableConfig config, long deadlineMs,
            TurnCancellation cancel, java.util.function.BiConsumer<String, String> sink,
            TurnScope scope) {
        try {
            // BY-2a3（E-124）：并行闸门分支——gate false=原路径逐字节；BZ-2b（R2-1）：
            // 非规划/回顾类请求不入并行管线——三条件完整复刻 F77 判定面，不满足即自然
            // 落 vendor 串行图（supervisor.invoke），守卫与兜底二合一
            if (parallelDispatchEnabled
                    && planningHeuristics.looksLikePrimaryIntent(userInput)
                    && !planningHeuristics.isRecallQuery(userInput)) {
                return invokeParallel(supervisor, userInput, config, deadlineMs, cancel, sink, scope);
            }
            // CY-F3 G-7：入口围栏（厂商回退路径——指令里的 {input} 是字面量，围栏必须在输入上）
            return supervisor.invoke(fencedInput(userInput), config);
        } catch (Exception e) {
            // CW-A4：中断信号原样上抛（原无条件包成 RuntimeException → 流式守卫 instanceof 恒假=死分支，
            // 中断回合回退 vendor Flux 继续烧预算）
            if (com.agentic.framework.workflow.supervisor.ReactiveBlockSupport.findRootCause(e)
                    instanceof com.agentic.framework.stream.cancellation.TurnInterruptedException tie) {
                throw tie;
            }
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
            SupervisorAgent supervisor, String userInput, RunnableConfig config, long deadlineMs,
            TurnCancellation cancel, java.util.function.BiConsumer<String, String> sink,
            TurnScope scope) throws Exception {
        // BZ-1 终版：vendor supervisor 图的消息路由对预填充产物不可靠（M20-2 三形态实弹：
        // 图内并行=状态损坏；消息注入后主代理 LLM 或盲重派或早 FINISH——LLM 判断非确定）。
        // 确定性接管：预执行对（并行）→ 缺员串行补跑 → 尾链 route→budget 顺序直调 →
        // 四键全量终态交回（后续响应组装/落库/trace/兜底链零改动）。
        List<com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Unit> pair =
                parallelPreExecutionUnits;
        if (pair.isEmpty()) {
            return invokeVendorGraph(supervisor, userInput, config);
        }
        // CI-E2：组合面表达——对=fan-out（ParallelTask 委托 ParallelPreExecutor）；日志锚
        // [ParallelPreExec] units=2 produced=[...] 经委托面逐字保留。
        // CI-E3 字节等价接线律：两键全关（cancel-on-interrupt=false 且 unit-deadline-ms=0）
        // ⇒ registry=null 且 deadline=0 ⇒ E1 重载直接委托既有 run()（老代码路径逐字节，
        // "默认关=现行为"从声称变成构造保证）。
        // CK-B1（G-19）：registry 容器 CopyOnWriteArrayList——填充在虚拟线程、取消方在请求线程，
        // 裸 ArrayList 无 happens-before（取消方可能读到半构建容器/丢条目）；TaskCtx 构造参数
        // 类型 List<CompletableFuture<?>> 不变
        java.util.List<java.util.concurrent.CompletableFuture<?>> compositeRegistry =
                workflowProperties != null && workflowProperties.getTask().isCancelOnInterrupt()
                        ? new java.util.concurrent.CopyOnWriteArrayList<>() : null;
        long compositeDeadlineAt = workflowProperties != null
                ? Math.max(0, workflowProperties.getTask().getUnitDeadlineMs()) : 0;
        if (compositeDeadlineAt > 0) {
            // 键值 vs 墙钟余量取小（BZ-audit2 墙感知守卫同族：预算重试预留 20s 不被 deadline 侵蚀）
            long wallRemaining = Math.max(0, deadlineMs - BUDGET_RETRY_RESERVE_MS);
            // CJ-B1/E-157：unit-deadline-ms=相对时长语义，TaskCtx.deadlineMs 契约=绝对墙钟
            // （epoch ms）——余量取小在相对域完成后换算绝对时点（原相对值直传=P1 潜伏：
            // remainingMs=deadlineMs-now≈负→全单元 1ms 超时静默回退 vendor 图）
            compositeDeadlineAt = Math.min(compositeDeadlineAt, wallRemaining)
                    + System.currentTimeMillis();
        }
        java.util.Set<String> sinkRecorded = java.util.concurrent.ConcurrentHashMap.newKeySet();
        com.agentic.framework.workflow.supervisor.task.TaskCtx compositeCtx =
                new com.agentic.framework.workflow.supervisor.task.TaskCtx(
                        userInput, config, compositeDeadlineAt, 1, compositeRegistry)
                        .withConcurrency(workflowProperties != null ? workflowProperties.getTask().getMaxConcurrency() : 0);
        if (scope.ledger() != null && scope.resumeBinding() != null) {
            compositeCtx = compositeCtx.withUnitResultSink((key, value) -> {
                if (recordQualifiedOutput(key, value, scope)) {
                    sinkRecorded.add(key);
                }
            });
        }
        // CJ-B1：宿主取消面字段自裸注册表 List 收敛为 TaskCtx（cancelAll 唯一入口）
        try {
                scope.setCompositeCtx(compositeCtx);
                if (cancel != null && cancel != TurnCancellation.NOOP) {
                    cancel.addCancelHook(compositeCtx::cancelAll); // CW-A4：流式路径线程中断面可达（原仅检查点链路）
                }
            // CM-A8：resume 短路——seed 含 outputKey 的并行单元直接注入种子产物（零 LLM 调用）；
            // 余员照常组合面执行；seed 空（非重试轮）=pendingPair==pair=零行为
            java.util.Map<String, String> resumeSeedMap =
                    scope.resumeBinding() != null ? scope.resumeBinding().seed() : null;
            java.util.List<com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Unit> pendingPair =
                    resumeSeedMap == null ? pair
                            : pair.stream().filter(u -> !resumeSeedMap.containsKey(u.outputKey())).toList();
            java.util.Map<String, Object> outputs = new java.util.LinkedHashMap<>();
            if (resumeSeedMap != null && !resumeSeedMap.isEmpty()) {
                java.util.List<String> seededNames = new java.util.ArrayList<>();
                for (com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Unit unit : pair) {
                    if (resumeSeedMap.containsKey(unit.outputKey())) {
                        outputs.put(unit.outputKey(), resumeSeedMap.get(unit.outputKey()));
                        seededNames.add(unit.name());
                    }
                }
                log.info("[ResumeLedger] resume short-circuit: seeded={} rerun={}",
                        seededNames,
                        pendingPair.stream()
                                .map(com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Unit::name)
                                .toList());
            }
            if (!pendingPair.isEmpty()) {
                if (sink != NOOP_SINK) {
                    sink.accept("supervisor", "并行预执行启动（" + pendingPair.size() + " 项："
                            + pendingPair.stream()
                                    .map(com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Unit::name)
                                    .collect(java.util.stream.Collectors.joining("、")) + "）");
                }
                com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Outcome pre =
                        // CK-B5（甲案）：真组合结构——叶子叶（扁平等价）；CW-A5 + 审计修复：透传配置 maxTotalLeaves（name="" 保扁平等价）
                        new com.agentic.framework.workflow.supervisor.task.ParallelTask(
                                "",
                                pendingPair.stream().<com.agentic.framework.workflow.supervisor.task.TaskComponent>map(
                                    com.agentic.framework.workflow.supervisor.task.LeafTask::new).toList(),
                                1,
                                workflowProperties != null
                                        ? workflowProperties.getTask().getMaxDepth() : 2,
                                resolveFanout(), // CX-H8：扇出单源（业务键显式配置优先，否则框架键）
                                workflowProperties != null
                                        ? workflowProperties.getTask().getMaxTotalLeaves()
                                        : com.agentic.framework.workflow.config.AgenticWorkflowProperties.Task.defaultMaxTotalLeaves())
                                .execute(compositeCtx);
                outputs.putAll(pre.values());
                // CR-A1：allOf join 收割后——成功键列表+失败键（缺产物=失败面）
                if (sink != NOOP_SINK) {
                    String okKeys = pendingPair.stream()
                            .map(com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Unit::outputKey)
                            .filter(outputs::containsKey)
                            .collect(java.util.stream.Collectors.joining("、"));
                    String failedKeys = pendingPair.stream()
                            .map(com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Unit::outputKey)
                            .filter(k -> !outputs.containsKey(k))
                            .collect(java.util.stream.Collectors.joining("、"));
                    sink.accept("supervisor", "并行预执行完成（" + okKeys
                            + (failedKeys.isEmpty() ? "" : "，失败:" + failedKeys) + "）");
                }
            }
            checkCancelled(cancel); // CM-A4：并行对完成后取消检查（键控；键 false=零行为）
            StringBuilder sections = new StringBuilder(userInput);
            // 缺员补跑（单单元串行）：预执行单侧失败时该节点回到串行直调（零整批失败）
            // CM-A4：补跑前取消检查——失败根因属于中断的单元不进入补跑集合（中断轮零图外补跑）
            for (com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Unit unit : pair) {
                if (outputs.containsKey(unit.outputKey())) {
                    continue;
                }
                checkCancelled(cancel); // CM-A4：每个补跑单元前取消检查
                // CR-A1：补跑发射（缺员串行补跑一条）
                if (sink != NOOP_SINK) {
                    sink.accept("supervisor", "补跑缺失产物：" + unit.outputKey());
                }
                // CI-E2：补跑=LeafTask（units=1 锚与现行单补跑语义一致；E3：复用同 ctx=同 registry/deadline）
                com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Outcome single =
                        new com.agentic.framework.workflow.supervisor.task.LeafTask(unit).execute(compositeCtx);
                outputs.putAll(single.values());
            }
            if (outputs.isEmpty()) {
                return invokeVendorGraph(supervisor, userInput, config);
            }
            sections.append(buildContextSections(outputs, pair));
            recordQualifiedOutputs(outputs, scope, sinkRecorded); // CM-A7/CW-A2b：并行对产出后补记未被叶回调记录的合格产物
            // 尾链顺序直调（每步以上游产物增强上下文；单步失败=该键缺席，下游继续）。
            // CI-E2 披露：尾链=逐子"增强输入"演进面（sections 随上一步产物增长），SequentialTask
            // （CJ-B1 已删死面）的共享定输入形状不适配；预算重试环=条件分支层——两者按方案预设
            // 出口保留原循环体（组合面外条件层，禁止为迁就组合面改写重试/增强语义）。
            // CV→CW-A3：循环体保留，调用面收敛为叶协议。
            for (com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Unit unit : sequentialTailUnits) {
                checkCancelled(cancel); // CM-A4：每个尾链单元前取消检查
                // CM-A8：尾链 step 命中 seed→直接拼接产物跳过 LLM 调用（产物同过合格面记录）
                if (resumeSeedMap != null && resumeSeedMap.containsKey(unit.outputKey())
                        && !outputs.containsKey(unit.outputKey())) {
                    String seededText = resumeSeedMap.get(unit.outputKey());
                    outputs.put(unit.outputKey(), seededText);
                    sections.append(buildContextSections(
                            java.util.Map.of(unit.outputKey(), seededText), List.of(unit)));
                    recordQualifiedOutputs(outputs, scope);
                    log.info("[ResumeLedger] resume short-circuit (tail): seeded={}", unit.name());
                    continue;
                }
                // CR-A1：尾链每单元前发射（friendly 名复用 SupervisorStreamExecutor.friendlyNode 文案风格）
                if (sink != NOOP_SINK) {
                    sink.accept("supervisor", "正在" + friendlyTailName(unit) + "…");
                }
                com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Outcome step =
                        new com.agentic.framework.workflow.supervisor.task.LeafTask(unit)
                                .execute(compositeCtx.withInput(sections.toString())); // CW-A3：尾链/重试复用叶协议（sink/deadline/取消注册表同源）
                if (!step.values().isEmpty()) {
                    outputs.putAll(step.values());
                    sections.append(buildContextSections(step.values(), List.of(unit)));
                    recordQualifiedOutputs(outputs, scope); // CM-A7：每个尾链 step 产出后（只记合格产物）
                }
            }
            // BZ-2c（R1-1/R11-2）：预算 1.2x 重试环（≤1 次）——超支时追加反馈段仅重跑两尾步
            // （preference/attractions 不重跑=省 token）；解析失败/budget 缺失=跳过（fail-safe 直通）
            int overrunState = budgetOverrunState(outputs);
            // BZ-audit4：重试判定观测（TRIGGERED/SKIP 两态均留原始值截断，判定不可见=不可审计）
            if (overrunState != BUDGET_RETRY_PASS) {
                log.info("[ParallelPipeline] budget overrun check: state={}, budgetRaw={}, costRaw={}",
                        overrunState == BUDGET_RETRY_TRIGGERED ? "TRIGGERED" : "SKIP",
                        truncateForLog(outputs.get("preference")),
                        truncateForLog(outputs.get("budgetEstimate")));
            }
            // CY-D6 op b：预算超支判定观测（该线程无 TraceContext 则不写，不额外传播）
            if (com.agentic.framework.trace.core.TraceContext.active()) {
                com.agentic.framework.trace.core.TraceContext.current().attribute("budget.overrun",
                        overrunState == BUDGET_RETRY_TRIGGERED ? "TRIGGERED"
                                : overrunState == BUDGET_RETRY_PASS ? "PASS" : "SKIP");
            }
            if (overrunState == BUDGET_RETRY_TRIGGERED) {
                double total = numericField(outputs.get("budgetEstimate"), "totalCost");
                double budget = numericField(outputs.get("preference"), "budget");
                // BZ-audit2：墙感知守卫——两尾步重跑预留 20s；余量不足跳过重试（保轮次完成优于
                // 重试触墙整轮超时；PLANNING 档墙 45s 下四节点贴近墙值，无守卫则重试易触墙）
                if (System.currentTimeMillis() + BUDGET_RETRY_RESERVE_MS > deadlineMs) {
                    log.info("[ParallelPipeline] budget overrun retry skipped: insufficient wall remaining, "
                            + "total={}, budget={}", total, budget);
                } else {
                checkCancelled(cancel); // CM-A4：预算重试前取消检查
                // CM-audit3：空白模板守卫（家族第 6 例 fail-safe 面）——缺模板跳过重试保轮次完成
                if (budgetRetryFeedbackTemplate == null || budgetRetryFeedbackTemplate.isBlank()) {
                    log.warn("[ParallelPipeline] budget overrun retry skipped: feedback template blank "
                            + "(new-constructed executor without agent wiring?), total={}, budget={}", total, budget);
                } else {
                // CR-A1：预算重试发射（重试环 ≤1 次，实跑前一条）
                if (sink != NOOP_SINK) {
                    sink.accept("supervisor", "预算重试（第 1 次）");
                }
                sections.append(budgetFeedback(total, budget, budgetRetryFeedbackTemplate)); // CK-D2a：实例字段穿透 static 面
                for (com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Unit unit : sequentialTailUnits) {
                    checkCancelled(cancel); // CM-A4：预算重试各尾链单元前取消检查
                    com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Outcome step =
                            new com.agentic.framework.workflow.supervisor.task.LeafTask(unit)
                                    .execute(compositeCtx.withInput(sections.toString())); // CW-A3：尾链/重试复用叶协议（sink/deadline/取消注册表同源）
                    if (!step.values().isEmpty()) {
                        outputs.putAll(step.values());
                        sections.append(buildContextSections(step.values(), List.of(unit)));
                        recordQualifiedOutputs(outputs, scope); // CW-A3（#138 根因④）：重试版产物回写台账
                    }
                }
                log.info("[ParallelPipeline] budget overrun retry executed: total={}, budget={}", total, budget);
                }
                }
            }
            OverAllState state = buildParallelInitialState(fencedInput(userInput)); // CY-F3 G-7：并行预执行入口围栏
            state.updateState(outputs);
            log.info("[ParallelPipeline] deterministic four-node complete: keys={}", outputs.keySet());
            return Optional.of(state);
        } finally {
            // CK-B1（G-19 轮终残留）：本轮组合面上下文用毕即清（成功/异常双路径）——
            // CV-A8a：清在请求域 scope 上（共享字段已删，跨轮误取消面根除）
            scope.clearComposite();
        }
    }

    /** CM-A7：合格产物台账记录（并行对产出后/每尾链 step 产出后）。不合格不记（防把降级结果锁死进重试）：
     *  文本非空+不含 {@link DegradeMarkers} 任一 marker；routePlan 过 isWellFormedRoutePlan；
     *  attractions 非空 JSON 数组；budgetEstimate JSON 不含 error 键；会话/幂等键空白=不记。 */
    private void recordQualifiedOutputs(java.util.Map<String, Object> outputs, TurnScope scope) {
        recordQualifiedOutputs(outputs, scope, java.util.Set.of());
    }

    private void recordQualifiedOutputs(java.util.Map<String, Object> outputs, TurnScope scope,
                                        java.util.Set<String> alreadyRecorded) {
        if (scope == null || scope.ledger() == null || scope.resumeBinding() == null || outputs == null) {
            return;
        }
        for (String outputKey : com.travel.domain.memory.SupervisorResultLedger.NODE_TO_OUTPUT_KEY.values()) {
            if (alreadyRecorded != null && alreadyRecorded.contains(outputKey)) {
                continue;
            }
            recordQualifiedOutput(outputKey, outputs.get(outputKey), scope);
        }
    }

    /** CW-A2b：单键合格产物台账记录（供叶完成点回调与批量收口共用，质量门逐字保留；实际写入返回 true）。 */
    static boolean recordQualifiedOutput(String outputKey, Object raw, TurnScope scope) {
        if (scope == null || outputKey == null || raw == null) {
            return false;
        }
        var ledger = scope.ledger();
        var binding = scope.resumeBinding();
        if (ledger == null || binding == null) {
            return false;
        }
        String sessionId = binding.sessionId();
        String cmid = binding.clientMessageId();
        if (sessionId == null || sessionId.isBlank() || cmid == null || cmid.isBlank()) {
            return false;
        }
        String text = raw instanceof org.springframework.ai.chat.messages.AssistantMessage am
                ? am.getText() : String.valueOf(raw);
        if (text == null || text.isBlank()) {
            return false;
        }
        if (com.travel.domain.agent.support.DegradeMarkers.MARKERS.stream().anyMatch(text::contains)) {
            return false; // 降级文案不入库
        }
        if ("routePlan".equals(outputKey) && !com.travel.domain.agent.render.SupervisorResponseSupport.isWellFormedRoutePlan(text)) {
            return false;
        }
        if ("attractions".equals(outputKey) && !isNonEmptyJsonArray(text)) {
            return false;
        }
        if ("preference".equals(outputKey) && !isJsonObject(text)) {
            return false;
        }
        if ("budgetEstimate".equals(outputKey) && !isJsonWithoutErrorKey(text)) {
            return false;
        }
        ledger.record(sessionId, cmid, outputKey, text);
        return true;
    }

    /** CM-A7：非空 JSON 数组判定（attractions 合格面；围栏剥离+解析容错，非法=不合格）。 */
    public static boolean isNonEmptyJsonArray(String text) {
        try {
            com.fasterxml.jackson.databind.JsonNode node = com.travel.common.util.JsonUtils.getMapper()
                    .readTree(com.travel.common.util.AgentOutputUtils.stripCodeFence(text));
            return node.isArray() && !node.isEmpty();
        } catch (Exception e) {
            return false;
        }
    }

    /** CM-A7：JSON 不含 error 键判定（budgetEstimate 合格面；非法/非对象=不合格）。 */
    public static boolean isJsonWithoutErrorKey(String text) {
        try {
            com.fasterxml.jackson.databind.JsonNode node = com.travel.common.util.JsonUtils.getMapper()
                    .readTree(com.travel.common.util.AgentOutputUtils.stripCodeFence(text));
            return node.isObject() && !node.has("error");
        } catch (Exception e) {
            return false;
        }
    }

    static boolean isJsonObject(String text) { return com.agentic.framework.core.content.StructuredOutputExtractor.extract(text).kind() == com.agentic.framework.core.content.StructuredOutputExtractor.Kind.OBJECT; }

    /** CM-A4：阶段边界取消检查（cancel-on-interrupt 键控；键 false=零行为=旧路径逐字节等价）。
     *  令牌经 invokeSupervisorSafely/invokeParallel 直传入参持有=不再依赖登记表 key 回查
     *  （消除协调器 finally 移除登记后的失效窗）。 */
    private void checkCancelled(TurnCancellation cancel) {
        if (cancel != null && workflowProperties != null
                && workflowProperties.getTask().isCancelOnInterrupt()) {
            cancel.throwIfCancelled();
        }
    }

    /** BZ-1：vendor 整图直调（预执行不可行时的完全回退=BY-2a3 原路径）。 */
    private Optional<OverAllState> invokeVendorGraph(
            SupervisorAgent supervisor, String userInput, RunnableConfig config) throws Exception {
        OverAllState state = buildParallelInitialState(fencedInput(userInput)); // CY-F3 G-7：厂商整图入口围栏
        RunnableConfig.Builder builder = config == null
                ? RunnableConfig.builder()
                : RunnableConfig.builder(config);
        builder.addMetadata("_stream_", false).addMetadata("_AGENT_", supervisor.name());
        return supervisor.getAndCompileGraph().invoke(state, builder.build());
    }

    /** BZ-1：上游产物→下游输入增强段。BZ-2d：XML 风格定界+真换行（修复字面 \n 缺陷），
     * 正文含 {@code <section} 字样一律转义=标题欺骗收敛（R3-5：下游 .st 零联动）。包私有=格式直测缝。 */
    public static String buildContextSections(
            java.util.Map<String, Object> outputs,
            List<com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Unit> units) {
        StringBuilder sb = new StringBuilder();
        for (com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Unit unit : units) {
            Object value = outputs.get(unit.outputKey());
            if (value instanceof String text && !text.isBlank()) {
                sb.append("\n\n<section name=\"").append(unit.outputKey()).append("\">\n")
                        .append(escapeSectionBody(text))
                        .append("\n</section>");
            }
        }
        return sb.toString();
    }

    /** BZ-2d：正文出现的 {@code <section} 开标记转义，防内容伪造节边界。 */
    public static String escapeSectionBody(String text) {
        return text.replace("<section", "&lt;section");
    }

    /** BZ-2c（R11-2）：重试判定三态——1=超支触发 / 0=未超支直通 / -1=解析失败或预算缺失跳过。 */
    public static final int BUDGET_RETRY_TRIGGERED = 1;
    public static final int BUDGET_RETRY_PASS = 0;
    public static final int BUDGET_RETRY_SKIP = -1;

    /** BZ-2c（R1-1 ④）：预算重试反馈文案——CK-D2a：yml 单源（travel.chat.supervisor.budget-retry-feedback，
     *  committed yml:367 在位）；CL-C10/E-169：码面长默认删（缺键=启动失败 fail-fast）。
     *  CM-audit3（E-168 家族第 6 例终修）：本类经 new 构造=@Value 永不注入，生产恒 null，
     *  首个超支轮 NPE（2026-11-08 E2E 实锚）——真接线=TravelSupervisorAgent 下传 setter；
     *  @Value 注解保留仅作文档（bean 化路径兜底）。空白守卫=缺模板跳过重试 fail-safe（与
     *  墙感知守卫同哲学：轮次完成优于重试）。 */
    @org.springframework.beans.factory.annotation.Value(
            "${travel.chat.supervisor.budget-retry-feedback}")
    private String budgetRetryFeedbackTemplate;

    /** CM-audit3：模板真接线面（AR-1 同款：new 构造经 Agent bean @Value 下传）。 */
    public void setBudgetRetryFeedbackTemplate(String template) {
        this.budgetRetryFeedbackTemplate = template;
    }

    /** CR-B2：扇出帽（ParallelTask 构造守卫用；Agent=bean 经 setter 下传=AR-1 同款；本类 new 构造，
     *  不加 @Value（注入永不发生——CM-audit3 判例））。
     *  CX-H8：缺省 -1=未显式配置——取框架键 agentic.workflow.task.max-fanout（见 {@link #resolveFanout()}）。 */
    private volatile int parallelMaxFanout = -1;

    /** CR-B2：扇出帽真接线面（AR-1 同款）。 */
    public void setParallelMaxFanout(int maxFanout) {
        this.parallelMaxFanout = maxFanout;
    }

    /** CX-H8：扇出单源——业务键显式配置（>0）优先；未配置（-1）取框架键
     *  {@code agentic.workflow.task.max-fanout}（缺省 8）。两键现网均无载体 → 解析为框架缺省 8 = 历史值。
     *  公开读取面（管理端/测试可观测当前生效的扇出帽）。 */
    public int resolveFanout() {
        if (parallelMaxFanout > 0) {
            return parallelMaxFanout;
        }
        return workflowProperties != null
                ? workflowProperties.getTask().getMaxFanout()
                : com.agentic.framework.workflow.config.AgenticWorkflowProperties.Task.defaultMaxFanout();
    }

    /**
     * BZ-2c（R11-2 可测性抽取，零语义变化）：预算超支三态判定——
     * 超支判定 {@code totalCost > 1.2 * budget && budget > 0}（R1-1 ⑤）；
     * totalCost/preference 非法或 budget 缺失/null → SKIP（fail-safe 直通，R1-1 补例）。
     */
    public static int budgetOverrunState(java.util.Map<String, Object> outputs) {
        double total = numericField(outputs.get("budgetEstimate"), "totalCost");
        double budget = numericField(outputs.get("preference"), "budget");
        if (total < 0 || budget < 0) {
            return BUDGET_RETRY_SKIP;
        }
        return (total > com.travel.common.constant.BudgetPolicy.OVERRUN_RATIO * budget && budget > 0)
                ? BUDGET_RETRY_TRIGGERED : BUDGET_RETRY_PASS;
    }

    /** BZ-2c（R11-2）：重试反馈段文本（真换行定界，供尾链重跑输入增强）。 */
    /** BZ-audit3：字符串数值字段的前导数字提取（"500"/"500元"→500.0）。 */
    public static final java.util.regex.Pattern NUMERIC_HEAD =
            java.util.regex.Pattern.compile("^\\s*([0-9]+(?:\\.[0-9]+)?)");

    /** BZ-audit4：观测日志用原始值截断（120 字符）。 */
    private static String truncateForLog(Object v) {
        if (v instanceof org.springframework.ai.chat.messages.AssistantMessage am) {
            v = am.getText();
        }
        if (!(v instanceof String t)) {
            return String.valueOf(v);
        }
        return t.length() <= 120 ? t : t.substring(0, 120) + "...";
    }

    /** BZ-audit2：预算重试两尾步的墙钟预留（ms）——余量不足跳过重试保整轮完成。 */
    public static final long BUDGET_RETRY_RESERVE_MS = 20_000L;

    public static String budgetFeedback(double total, double budget, String ymlTemplate) {
        // CL-C10/E-169：FALLBACK 常量删——yml 单源，空=ISE（缺配置 fail-fast 非静默回退）
        if (ymlTemplate == null || ymlTemplate.isBlank()) {
            throw new IllegalStateException(
                    "travel.chat.supervisor.budget-retry-feedback 未配置或为空（E-148 fail-fast）");
        }
        String template = ymlTemplate;
                return "\n\n" + template
                .formatted(money(total), money(budget), money(total - budget)) + "\n";
    }

    /** BZ-2c（R2-5 零新建）：产物字符串→JSON 数值字段——围栏剥离复用 AgentOutputUtils、
     * 读取复用 JsonUtils.getMapper()；异常/缺字段/非数值回 -1。 */
    private static double numericField(Object output, String field) {
        // BZ-audit5：并行 outputs 的值实为 AssistantMessage 对象（textContent 载 JSON），
        // 非 String——audit4 观测日志实弹揪出（instanceof String 首行即拒=恒 SKIP 死功能）
        if (output instanceof org.springframework.ai.chat.messages.AssistantMessage am) {
            output = am.getText();
        }
        if (!(output instanceof String raw) || raw.isBlank()) {
            return -1d;
        }
        try {
            com.fasterxml.jackson.databind.JsonNode node = com.travel.common.util.JsonUtils.getMapper()
                    .readTree(com.travel.common.util.AgentOutputUtils.stripCodeFence(raw));
            com.fasterxml.jackson.databind.JsonNode value = node.get(field);
            if (value == null) {
                return -1d;
            }
            if (value.isNumber()) {
                return value.asDouble();
            }
            // BZ-audit3：轻模型常把数值字段发成字符串（"152"/"152元"）——前导数字容错，
            // 否则预算重试环在生产静默失效（isNumber 判死→SKIP）
            java.util.regex.Matcher m = NUMERIC_HEAD.matcher(value.asText());
            return m.find() ? Double.parseDouble(m.group(1)) : -1d;
        } catch (Exception e) {
            return -1d;
        }
    }

    /** BZ-2c：整数面金额显示（无小数尾巴；小数保留原值）。 */
    private static String money(double v) {
        return v == Math.floor(v) ? String.valueOf((long) v) : String.valueOf(v);
    }

    /**
     * BY-2a3：并行 initialState 五键合并策略注册（messages=APPEND；
     * preference/attractions/routePlan/budgetEstimate=REPLACE——键面=四节点 outputKey()
     * 契约实测名）。包内可见=注册断言单测直验面（keyStrategies() 访问器）。
     */
    public OverAllState buildParallelInitialState(String userInput) {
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
    public void setParallelPreExecutionUnits(
            List<com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Unit> units) {
        this.parallelPreExecutionUnits = List.copyOf(units);
    }

    /** BZ-1：尾链单元注入（route_arrangement → budget_estimation 顺序）。 */
    public void setSequentialTailUnits(
            List<com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Unit> units) {
        this.sequentialTailUnits = List.copyOf(units);
    }

    /** CR-A1：尾链友好文案（复用 SupervisorStreamExecutor.friendlyNode 文案风格：编排每日行程/估算预算）。 */
    private static String friendlyTailName(com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Unit unit) {
        String key = unit.outputKey() == null ? "" : unit.outputKey();
        if (key.contains("route")) {
            return "编排每日行程";
        }
        if (key.contains("budget")) {
            return "估算预算";
        }
        return unit.name() == null ? "" : unit.name();
    }

}
