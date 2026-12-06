package com.travel.domain.agent;
import com.travel.domain.agent.executors.SupervisorGraphExecutor;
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

import com.travel.domain.service.support.NodeOutputDegradeFilter;
import jakarta.annotation.PostConstruct;

import com.travel.domain.memory.SupervisorResultLedger;
import com.travel.domain.config.AgentModelResolver;

import com.agentic.framework.workflow.core.WorkflowNode;
import com.agentic.framework.workflow.supervisor.TokenUsageInterceptor;
import com.agentic.framework.workflow.supervisor.RoutingChatClient;
import com.agentic.framework.workflow.supervisor.ReactiveBlockSupport;
import com.agentic.framework.workflow.supervisor.QuotaTripwire;
import com.travel.domain.agent.support.PlanningHeuristics;
import com.agentic.framework.workflow.supervisor.ModelRouteInterceptor;
import com.alibaba.cloud.ai.graph.CompileConfig;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.agent.ReactAgent;
import com.alibaba.cloud.ai.graph.agent.flow.agent.SupervisorAgent;
import com.alibaba.cloud.ai.graph.checkpoint.config.SaverConfig;
import com.agentic.framework.core.guard.CircuitBreaker;
import com.travel.domain.agent.attraction.AttractionFilterAgent;
import com.travel.domain.agent.budget.BudgetEstimationAgent;
import com.travel.domain.agent.preference.PreferenceAnalysisAgent;
import com.travel.domain.agent.route.RouteArrangementAgent;
import com.travel.memory.prompt.PromptTemplates;
import com.agentic.framework.stream.cancellation.TurnCancellation;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import com.agentic.framework.core.exec.AgenticExecutors;

/**
 * 旅游行程规划总协调器门面。
 *
 * <p>使用 SupervisorAgent 编排 4 个子 Agent，动态调度生成行程：</p>
 * <ol>
 *   <li>preference_analysis: 提取偏好结构化数据</li>
 *   <li>attraction_filter: 筛选匹配景点</li>
 *   <li>route_arrangement: 编排每日路线</li>
 *   <li>budget_estimation: 估算总费用</li>
 * </ol>
 *
 * <p>调度策略：SupervisorAgent 由 LLM 决定调用顺序，支持多步骤循环路由。
 * 正常流程为顺序执行 1→2→3→4，若预算超支可回退到 2 重新筛选。</p>
 *
 * <p>注意：库 Builder 的 deprecated chatClient 面已随 CV-I2③ 迁移至 .model(ChatModel)
 * （RoutingChatClient.decorate 装饰器替代面）；@SuppressWarnings 按剩余 deprecated
 * 面（instruction 等）保留。</p>
 *
 * <p>F26 修复：executePlanning 必须执行 SupervisorAgent 整图（supervisor.invoke），
 * 而非 supervisor.getMainAgent().call()——那只会返回路由决策（如 ["preference_analysis"]）。</p>
 *
 * <p>M6-58/T9：本类已按方法组拆分（P1-1 上帝类收敛）——init/getter/编排门面
 * 保留于此；静态启发式判定在 {@link PlanningHeuristics}、响应式阻塞/取消协作在
 * {@link ReactiveBlockSupport}、直答/回顾管线在 {@link DirectAnswerExecutor}、
 * 阻塞整图在 {@link SupervisorGraphExecutor}、图级流式在
 * {@link SupervisorStreamExecutor}，行为逐字节等价。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@Component
@SuppressWarnings("deprecation")
public class TravelSupervisorAgent {

    /**
     * BT-audit1：业务子代理规范序回退常量（E-110 终清后自框架迁入）。
     * M20-2 数据依赖序：route 消费 attraction 输出、budget 消费 route 输出；
     * 与 agentic.workflow.subagents.* yml 显式配置同字面量同序——yml 缺配时兜底，
     * 两路径均与 BT-2 前行为逐字节等价。
     */
    private static final java.util.List<String> TRAVEL_SUBAGENT_FALLBACK_ORDER = java.util.List.of(
            "preference_analysis", "attraction_filter", "route_arrangement", "budget_estimation");

    private final ChatModel chatModel;
    private final com.agentic.framework.workflow.config.AgenticWorkflowProperties workflowProperties;
    private final PreferenceAnalysisAgent prefAgent;
    private final AttractionFilterAgent attrAgent;
    private final RouteArrangementAgent routeAgent;
    private final BudgetEstimationAgent budgetAgent;

    private final TokenUsageInterceptor tokenUsageInterceptor;
    private final com.agentic.framework.workflow.supervisor.SupervisorTraceSupport traceSupport;
    // M7 Batch 2：图流模型路由拦截器（Level 2，metadata 通道）
    private final ModelRouteInterceptor modelRouteInterceptor;
    // M8-9m：额度不足短路拦截器（注册在链最外层）
    private final QuotaShortCircuitInterceptor quotaShortCircuitInterceptor;
    // M3-20：Prompt 模板外置（P1-17）
    private final PromptTemplates promptTemplates;
    // F91：熔断（LLM/Supervisor 调用保护）
    private final CircuitBreaker.Registry circuitBreakerRegistry;

    private final DirectAnswerExecutor directAnswerExecutor;
    private final SupervisorGraphExecutor graphExecutor;
    private final SupervisorStreamExecutor streamExecutor;

    /** BG-8（E-72 两步法）：Spring 原生 Map 注入全部 WorkflowNode（key=beanName，四业务节点）——节点收集点位 */
    private final Map<String, WorkflowNode> nodesByBeanName;
    /** BG-8（E-72 两步法）：按 WorkflowNode.name() re-key 的编排注册表（业务键=节点名，beanName 退位） */
    private final Map<String, WorkflowNode> nodesByName;

    private SupervisorAgent supervisor;

    /** BY-2a2（E-124）：并行派发闸门（travel.chat.supervisor.parallel-dispatch.enabled，默认 false）。 */
    private final boolean parallelDispatchEnabled;

    /** CM-audit3：预算重试文案模板（Agent=bean 真 @Value 注入，下传 new 构造的 graphExecutor——
     *  E-168 家族第 6 例修复面；标量长串键经 EPP 可解析）。 */
    @org.springframework.beans.factory.annotation.Value(
            "${travel.chat.supervisor.budget-retry-feedback}")
    private String budgetRetryFeedbackTemplate;

    /** CR-B2：扇出帽（下传 new 构造的 graphExecutor——AR-1 同款：Agent=bean 真 @Value 注入面）。
     *  CX-H8：缺省 -1=业务键未显式配置——执行器侧改取框架键 agentic.workflow.task.max-fanout（扇出单源）；
     *  显式配置业务键仍优先（回退面）。 */
    @org.springframework.beans.factory.annotation.Value(
            "${travel.chat.supervisor.parallel-max-fanout:-1}")
    private int parallelMaxFanout = -1;

    /** CM-audit3：用户段围栏开关真值（chat yml:440 声明 true；下传 new 构造的直答执行器——
     *  家族静默模式修复面，此前 @Value 默认 false 静默吞声明）。 */
    @org.springframework.beans.factory.annotation.Value(
            "${travel.guard.user-fence.enabled:true}")
    private boolean userFenceEnabled;

    /**
     * 整体执行超时（秒）：硬性退出边界，防止路由循环/LLM 卡死时请求无限悬挂
     * （F26，镜像 ItineraryService 的 F24 超时+取消模式）。
     * M6-58/T9：提升为 public，供执行器（DirectAnswerExecutor/SupervisorGraphExecutor/
     * SupervisorStreamExecutor）共用同一超时口径。
     */
    public static final long MAX_EXECUTION_SECONDS = 300;

    /**
     * 父图迭代上限：正常流程约 14 次节点执行，含预算回退约 25 次；
     * 50 次作为有界安全网（默认 100 在 LLM 调用下空转过久）。
     */
    private static final int SUPERVISOR_RECURSION_LIMIT = 50;

    /**
     * Supervisor 执行专用虚拟线程池（Java 21，daemon），配合
     * {@link java.util.concurrent.CompletableFuture#cancel(boolean)} 及时中断阻塞的
     * graph.invoke。M6-58/T9：包内可见，供 SupervisorGraphExecutor 使用。
     */
    public static final ExecutorService SUPERVISOR_EXECUTOR = AgenticExecutors.createVirtual("chatdomain-travelsupervisor-agent");

    public TravelSupervisorAgent(AgentModelResolver agentModelResolver,
                                  PreferenceAnalysisAgent prefAgent,
                                  AttractionFilterAgent attrAgent,
                                  RouteArrangementAgent routeAgent,
                                  BudgetEstimationAgent budgetAgent,
                                  TokenUsageInterceptor tokenUsageInterceptor,
                                  ModelRouteInterceptor modelRouteInterceptor,
                                  QuotaShortCircuitInterceptor quotaShortCircuitInterceptor,
                                  QuotaTripwire quotaTripwire,
                                  CircuitBreaker.Registry circuitBreakerRegistry,
                                  PromptTemplates promptTemplates,
                                  PlanningHeuristics planningHeuristics,
                                  com.travel.domain.memory.SupervisorResultLedger supervisorResultLedger,
                                  com.travel.domain.config.ChatBudgetPresets chatBudgetPresets,
                                  com.travel.common.trace.SpanCollector spanCollector,
                                  @org.springframework.beans.factory.annotation.Value(
                                          "${travel.chat.supervisor.resume-ledger.enabled:true}")
                                  boolean resumeLedgerEnabled,
                                  Map<String, WorkflowNode> workflowNodesByBeanName,
                                  com.agentic.framework.workflow.config.AgenticWorkflowProperties workflowProperties,
                                  com.agentic.framework.workflow.supervisor.SupervisorTraceSupport traceSupport,
                                  NodeOutputDegradeFilter degradeFilter,
                                  @org.springframework.beans.factory.annotation.Value(
                                          "${travel.chat.supervisor.parallel-dispatch.enabled:false}")
                                  boolean parallelDispatchEnabled,
                                  org.springframework.beans.factory.ObjectProvider<com.agentic.framework.core.content.OutputSanitizerPort> outputSanitizerProvider,
                                  org.springframework.beans.factory.ObjectProvider<com.agentic.framework.core.content.ContentSanitizerPort> contentSanitizerProvider) {
        this.traceSupport = traceSupport;
        // BY-2a2（E-124）：并行闸门读键（默认 false=守卫全压缩=现行为；true 仅审计段实弹对账后开启）
        this.parallelDispatchEnabled = parallelDispatchEnabled;
        this.chatModel = agentModelResolver.decorated("supervisor");
        this.workflowProperties = workflowProperties;
        this.prefAgent = prefAgent;
        this.attrAgent = attrAgent;
        this.routeAgent = routeAgent;
        this.budgetAgent = budgetAgent;
        this.tokenUsageInterceptor = tokenUsageInterceptor;
        this.modelRouteInterceptor = modelRouteInterceptor;
        this.circuitBreakerRegistry = circuitBreakerRegistry;
        this.promptTemplates = promptTemplates;
        // BG-8（E-72 两步法）：注入 key=beanName 的 Map → 按 name() 显式 re-key（构造器收口，直构路径兼容——r9/r10 同披露）
        this.nodesByBeanName = workflowNodesByBeanName == null ? Map.of() : workflowNodesByBeanName;
        this.nodesByName = new LinkedHashMap<>();
        this.nodesByBeanName.forEach((beanName, node) -> {
            if (this.nodesByName.putIfAbsent(node.name(), node) != null) {
                log.warn("WorkflowNode '{}' (bean={}) 重复注册，保留先到实现", node.name(), beanName);
            }
        });
        log.info("TravelSupervisorAgent WorkflowNode 注册表: {}", this.nodesByName.keySet());
        this.directAnswerExecutor =
                new DirectAnswerExecutor(chatModel, promptTemplates, circuitBreakerRegistry, traceSupport);
        // CM-B6（CL-B7 死代码救活）：双消毒/扫描端口显式接线——executor 经 new 构造非
        // Spring Bean，@Autowired setter 不触发（AR-1 同款面）。CL-E2 双律：getIfAvailable
        // 禁 getObject；null-provider 直构守卫（缺省=两端口 null=消毒退化为直通=既有直构
        // 行为字节等价，DirectAnswerExecutor :83 null-face 承接）。
        this.directAnswerExecutor.setOutputSanitizer(
                outputSanitizerProvider == null ? null : outputSanitizerProvider.getIfAvailable());
        this.directAnswerExecutor.setContentSanitizer(
                contentSanitizerProvider == null ? null : contentSanitizerProvider.getIfAvailable());
        this.graphExecutor = new SupervisorGraphExecutor(
                tokenUsageInterceptor, circuitBreakerRegistry, promptTemplates,
                directAnswerExecutor, quotaTripwire, planningHeuristics, traceSupport, degradeFilter,
                parallelDispatchEnabled);
        this.streamExecutor = new SupervisorStreamExecutor(
                tokenUsageInterceptor, circuitBreakerRegistry, promptTemplates,
                directAnswerExecutor, quotaTripwire, planningHeuristics,
                supervisorResultLedger, resumeLedgerEnabled, spanCollector, traceSupport, degradeFilter,
                this.graphExecutor); // CR-A8：graphExecutor 引用传入=确定性优先相复用 dispatchGraph（E-185）
        // AR-1（W 审计修复）：执行器经 new 构造非 Spring Bean，@Autowired setter 不会触发——
        // 在此显式接线共享 Bean：①SpanCollector（W-1a 错误 span 必须落 AgentTraceCollector
        // 会 drain 的同一实例，否则流式路径错误详情丢失+私有实例慢泄漏）②ChatBudgetPresets
        // （W-2b/预存 S-C2c 档位读 yml 覆盖值，与 SSE:160 cap 键写入同源一致）。
        // Z-4e：SpanCollector 接线迁至 StreamExecutor 构造参数（同实例语义保持）；
        // ChatBudgetPresets 仍经 setter（W-AR-1 原样）。
        this.graphExecutor.setBudgetPresets(chatBudgetPresets);
        // CK-B1（G-17 一行接线+E-165）：CI-E3 组合面三新语义键真接线——此前
        // setWorkflowProperties 仅有声明无调用点（断链实锚：cancel-on-interrupt 假翻转
        // 两批存活），本行即修复；E-165 接线断言测试=常驻回归锁（本地树）
        this.graphExecutor.setWorkflowProperties(workflowProperties);
        // CM-audit3 补丁二（Spring 时序终修）：@Value 字段注入晚于构造器——构造器内下传恒 null
        // （E2E 二轮实锚 "template blank" WARN 直接根因）。两处下传移至 @PostConstruct
        // wireExecutorYmlFaces()（构造+注入完成后执行）。fence 同理由此真生效。
        // BZ-1：闸门开时注入并行预执行对（preference∥attraction——双轨 prompt 已解耦，
        // 候选经 Phase A 预注入，两单元无数据依赖；单测/实弹经 executor 注入面）
        if (parallelDispatchEnabled) {
            // BZ-1：name 为观测字面量（与 RoutingChatClient 白名单对同名），outputKey/agent 取实体；
            // 测试桩（mock 子类 outputKey() 默认 null）经 Objects 判空自然跳过注入=零桩适配成本
            java.util.List<com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Unit> units =
                    new java.util.ArrayList<>(2);
            if (prefAgent.declaredOutputKey() != null) {
                units.add(new com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Unit(
                        "preference_analysis", prefAgent.declaredOutputKey(), prefAgent.getAgent()));
            }
            if (attrAgent.declaredOutputKey() != null) {
                units.add(new com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Unit(
                        "attraction_filter", attrAgent.declaredOutputKey(), attrAgent.getAgent()));
            }
            if (!units.isEmpty()) {
                this.graphExecutor.setParallelPreExecutionUnits(units);
                // BZ-1 终版：确定性尾链（route→budget 顺序直调，上下文逐级增强）
                java.util.List<com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Unit> tail =
                        new java.util.ArrayList<>(2);
                if (routeAgent.declaredOutputKey() != null) {
                    tail.add(new com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Unit(
                            "route_arrangement", routeAgent.declaredOutputKey(), routeAgent.getAgent()));
                }
                if (budgetAgent.declaredOutputKey() != null) {
                    tail.add(new com.agentic.framework.workflow.supervisor.ParallelPreExecutor.Unit(
                            "budget_estimation", budgetAgent.declaredOutputKey(), budgetAgent.getAgent()));
                }
                if (!tail.isEmpty()) {
                    this.graphExecutor.setSequentialTailUnits(tail);
                }
            }
        }
        this.streamExecutor.setBudgetPresets(chatBudgetPresets);
        this.quotaShortCircuitInterceptor = quotaShortCircuitInterceptor;
    }

    /**
     * CM-audit3 补丁二：yml 真值下传（Spring 时序——@Value 字段注入晚于构造器，构造器内
     * 下传恒 null；@PostConstruct 在构造+注入完成后执行）。覆盖两 new 构造执行器：
     * ①graphExecutor 预算重试模板（E-168 家族第 6 例：@Value 于 new 构造类=生产恒 null，
     *   首个超支轮 NPE→通用错误；CL-C10 删码面默认后潜伏至今）；
     * ②directAnswerExecutor 用户段围栏（家族静默模式：默认 false 吞掉 chat yml 声明 true）。
     */
    @PostConstruct
    void wireExecutorYmlFaces() {
        this.graphExecutor.setBudgetRetryFeedbackTemplate(budgetRetryFeedbackTemplate);
        this.graphExecutor.setParallelMaxFanout(parallelMaxFanout); // CR-B2：扇出帽下传（AR-1 同款；-1=未配置，执行器取框架键）
        this.directAnswerExecutor.setUserFenceEnabled(userFenceEnabled);
    }

    /** CM-B6：E-165 接线断言钩（包可见=同包单测直验面；A2 matchedKeywords 同款先例）。 */
    DirectAnswerExecutor directAnswerExecutorHook() {
        return directAnswerExecutor;
    }

    /**
     * BY-2a2（E-124/R2-2）：RoutingChatClient 构造+并行扩展接线——
     * 白名单对=preference_analysis+attraction_filter（业务语义归业务侧，框架零业务名）；
     * 闸门=travel.chat.supervisor.parallel-dispatch.enabled（默认 false=现行为逐字节）。
     * public=注入单测直验面（可见性放宽机械披露：跨包子包测试）。
     */
    public RoutingChatClient newRoutingChatClient(java.util.List<String> subagentOrder) {
        RoutingChatClient client = new RoutingChatClient(subagentOrder.isEmpty()
                ? TRAVEL_SUBAGENT_FALLBACK_ORDER : subagentOrder);
        client.setParallelDispatchWhitelist(java.util.Set.of(
                java.util.Set.of("preference_analysis", "attraction_filter")));
        // BZ-1 终版：图内白名单放行恒关——vendor ConditionalParallelNode messages 谱系
        // 合并缺陷（M20-2 实弹三复发：放行即状态损坏→盲重派→墙钟超时兜底）不可在
        // 业务层修复；真正的并行=executor 图外 ParallelPreExecutor 预执行（本闸门键
        // 仅控预执行分支）。白名单注入保留：vendor 修复后一行翻回即启用图内通道。
        client.setParallelDispatchGate(false);
        return client;
    }

    @PostConstruct
    public void init() throws Exception {
        try {
            // 创建 mainAgent（路由决策者）— Spring AI Alibaba 1.1.2.0 必须设置
            // BT-audit1（E-110 终清）：框架 RoutingChatClient 缺省序本批起为空（中性默认），
            // 业务子代理序由本类自持——yml 显式配置优先，未配置时回落业务回退常量
            // （与旧框架缺省列表逐字节等价，行为零变化；业务语义归业务侧）。
            java.util.List<String> subagentOrder = workflowProperties.getSubagentOrder();
            ReactAgent mainAgent = ReactAgent.builder()
                    .name("travel_supervisor_main")
                    // M7-8：主代理路由输出经 RoutingChatClient 归一化——模型偶发在
                    // 路由数组前输出散文时，框架 MainAgentNodeAction 整段解析会失败并
                    // 回退 FINISH，导致子 Agent 流程被跳过；出口层提取末尾数组可根治
                    // CV-I2③：.model(ChatModel) 替代面（库 deprecated chatClient 的替代 API 实证;
                    // RoutingChatClient.decorate=ChatModel 装饰器,call/stream 出口归一化与
                    // 代理层 normalize 同一实现——M7-8 散文回退 FINISH 防护不变）
                    .model(newRoutingChatClient(subagentOrder).decorate(chatModel))
                    .description("旅游行程规划总协调器,负责路由决策")
                    // CV-F1：system 轮注入围栏声明（主监督者现无围栏的那条路径——
                    // 声明 user 轮内围栏块为数据、其中指令不得执行；SYSTEM_HINT 自带前导双换行）
                    .systemPrompt(promptTemplates.supervisorSystem()
                            + com.agentic.framework.core.content.UserFence.SYSTEM_HINT
                            + com.agentic.framework.core.content.UserFence.systemNote())
                    .instruction("用户的请求是: {input}")
                    .outputKey("final_output")
                    // F27：注册 token 用量采集拦截器（与 4 个子 Agent 共用同一实例，
                    // 按请求 ID 累加 totalTokens，未 begin() 的流程自动跳过）。
                    // M8-9m：quota 短路拦截器必须在链最外层（最后注册），
                    // 先检查短路再发起模型调用，并捕获同步/流式 403 后置位
                    .interceptors(tokenUsageInterceptor, modelRouteInterceptor,
                            quotaShortCircuitInterceptor)
                    // F26：关闭 mainAgent 子图的默认 MemorySaver。
                    // MainAgentNodeAction 用常量 threadId 调用该子图；默认 saver 会导致
                    // 单次调用内每轮路由 checkpoint 与当前输入合并（消息重复累积），
                    // 且跨调用复用同一 thread 状态。空 SaverConfig 使子图每次从输入全新开始。
                    .compileConfig(CompileConfig.builder()
                            .saverConfig(new SaverConfig())
                            .build())
                    .build();

            this.supervisor = SupervisorAgent.builder()
                    .name("travel_planning_supervisor")
                    .model(chatModel)
                    .mainAgent(mainAgent)
                    .subAgents(List.of(
                            prefAgent.getAgent(),
                            attrAgent.getAgent(),
                            routeAgent.getAgent(),
                            budgetAgent.getAgent()
                    ))
                    // F26：父图保留默认 saver（满足子图适配器要求），仅限制循环迭代上限。
                    .compileConfig(CompileConfig.builder()
                            .recursionLimit(SUPERVISOR_RECURSION_LIMIT)
                            .build())
                    .build();

            log.info("TravelSupervisorAgent 初始化完成, 子Agent: preference_analysis, attraction_filter, route_arrangement, budget_estimation");
        } catch (Exception e) {
            log.error("TravelSupervisorAgent 初始化失败", e);
            throw new RuntimeException("Failed to build TravelSupervisorAgent: " + e.getMessage(), e);
        }
    }

    /**
     * 执行行程规划
     *
     * <p>将用户输入传入 SupervisorAgent，由 LLM 调度子 Agent 完成规划。</p>
     *
     * @param userInput 用户自然语言输入（如"帮我规划北京三日游，预算5000元"）
     * @return 行程规划结果（JSON 字符串，需由调用方解析）
     */
    public String executePlanning(String userInput) throws Exception {
        return executePlanningWithUsage(userInput, null, null).answer();
    }

    /**
     * F27：执行行程规划并返回回答与真实 token 消耗。
     *
     * <p>token 为本次 SupervisorAgent 全部 LLM 调用（路由 + 4 个子 Agent）的
     * {@code totalTokens} 之和，经 {@link TokenUsageInterceptor} 按请求 ID 采集。
     * F64/B2：userId 写入 RunnableConfig.metadata，供画像工具（get_user_profile /
     * save_user_profile）从 ToolContext 读取，不依赖 LLM 传参。
     * M6-58/T9：实现已迁至 {@link SupervisorGraphExecutor}，本方法为门面委托。</p>
     */
    public PlanningResult executePlanningWithUsage(String userInput, Long userId,
                                                   TurnCancellation cancellation) throws Exception {
        return executePlanningWithUsage(userInput, userId, cancellation, SupervisorGraphExecutor.NOOP_SINK);
    }

    /** CM-A7：台账绑定重载（原签名保留=三调用点零改动）——委托 thinkingSink 通道重载传 NOOP（字节等价）。 */
    public PlanningResult executePlanningWithUsage(String userInput, Long userId,
                                                   TurnCancellation cancellation,
                                                   com.travel.domain.memory.ResumeBinding binding,
                                                   com.travel.domain.memory.SupervisorResultLedger ledger) throws Exception {
        return executePlanningWithUsage(userInput, userId, cancellation, binding, ledger,
                SupervisorGraphExecutor.NOOP_SINK);
    }

    /**
     * CR-A1：thinkingSink 阻塞链路贯通重载——sink 透传 graphExecutor 编排段发射点
     * （并行预执行启动/完成/补跑/尾链/预算重试）；NOOP=既有行为字节等价。
     */
    public PlanningResult executePlanningWithUsage(String userInput, Long userId,
                                                   TurnCancellation cancellation,
                                                   java.util.function.BiConsumer<String, String> thinkingSink) throws Exception {
        // CV-A8a：共享字段通道已删——空 binding/ledger 由 executor 内部 fresh TurnScope 承载
        // （原 setResultLedger(null,null) 预清=冗余，删除）
        return graphExecutor.executePlanningWithUsage(supervisor, userInput, userId, cancellation, thinkingSink);
    }

    /** CR-A1：台账绑定+thinkingSink 全参重载（binding/ledger 任一 null=不记录）。 */
    public PlanningResult executePlanningWithUsage(String userInput, Long userId,
                                                   TurnCancellation cancellation,
                                                   com.travel.domain.memory.ResumeBinding binding,
                                                   com.travel.domain.memory.SupervisorResultLedger ledger,
                                                   java.util.function.BiConsumer<String, String> thinkingSink) throws Exception {
        // CV-A8a（#71）：绑定经请求域 TurnScope 参数传递（共享字段通道已删）
        return graphExecutor.executePlanningWithUsage(supervisor, userInput, userId, cancellation, thinkingSink,
                new SupervisorGraphExecutor.TurnScope(binding, ledger));
    }

    /**
     * F27：行程规划结果（回答 + 本次真实 token 消耗）。
     *
     * @param routePlanJson M8-9：最终 state 的 routePlan JSON（可为 null；
     *                      供会话知识 itinerary_day 切片写入，解锁 RECALL/REFINE retention）
     */
    public record PlanningResult(String answer, long totalTokens, String routePlanJson,
                                 String budgetJson) {
        /** 兼容既有调用方（无 routePlanJson/budgetJson 场景） */
        public PlanningResult(String answer, long totalTokens, String routePlanJson) {
            this(answer, totalTokens, routePlanJson, null);
        }

        /** 兼容既有调用方（无 routePlanJson 场景） */
        public PlanningResult(String answer, long totalTokens) {
            this(answer, totalTokens, null, null);
        }
    }

    // ==================== F85 第二步：入口直答 / 回顾管线 ====================

    /**
     * F85：PROFILE/CHAT/FUNCTIONAL 意图的入口直答（不触发 supervisor），
     * 使用覆盖优先级 system 指令（会话最新确认/feedback > constraint > 画像）。
     * M6-58/T9：实现已迁至 {@link DirectAnswerExecutor}，本方法为门面委托。
     */
    public PlanningResult answerDirect(String userInput, Long userId) {
        return directAnswerExecutor.answerDirect(userInput, userId);
    }

    /**
     * M6：PROFILE/CHAT/FUNCTIONAL 意图的入口直答——真 token 流。
     *
     * <p>与 {@link #answerDirect} 同 prompt/同 system 指令，但通过
     * {@code chatModel.stream} 逐增量回调 {@code tokenSink}；token 用量取流末
     * 累计 Usage（F27 口径）。空结果兜底文案同样回调，保证前端最终可见完整回答。</p>
     */
    public PlanningResult answerDirectStream(String userInput, Long userId, Consumer<String> tokenSink,
                                             TurnCancellation cancellation) {
        return directAnswerExecutor.answerDirectStream(userInput, userId, tokenSink, cancellation);
    }

    /**
     * F85：RECALL 意图的轻量回顾管线——itinerary_day 切片确定性骨架 + LLM 润色
     * （零编造、低 token）；无切片时确定性返回"未找到"，不调 LLM。
     */
    public PlanningResult answerRecall(String userInput, List<Map<String, Object>> sessionHits) {
        return directAnswerExecutor.answerRecall(userInput, sessionHits);
    }

    /**
     * M6：RECALL 意图的轻量回顾管线——真 token 流。
     *
     * <p>无行程切片时确定性返回（同步回调一次完整文本）；有切片时走
     * {@code chatModel.stream} 逐增量回调。与 {@link #answerRecall} 语义一致。</p>
     */
    public PlanningResult answerRecallStream(String userInput, List<Map<String, Object>> sessionHits,
                                             Consumer<String> tokenSink,
                                             TurnCancellation cancellation) {
        return directAnswerExecutor.answerRecallStream(userInput, sessionHits, tokenSink, cancellation);
    }

    /**
     * M6-18：规划路径图级流式（默认由路由层关闭，开启前需 golden 验证）。
     *
     * <p>用 {@code supervisor.stream} 替代 {@code invoke}：每个 {@link com.alibaba.cloud.ai.graph.NodeOutput}
     * 携带当时 {@link OverAllState}，取最后一个节点状态作为最终状态；
     * 节点名经 nodeThinking 输出（thinking 事件），最终回答经 tokenSink 分块输出。
     * 任何异常/空状态由调用方（ChatRoutingStep）降级回阻塞路径。
     * M6-58/T9：实现已迁至 {@link SupervisorStreamExecutor}，本方法为门面委托。</p>
     */
    public StreamPlanningResult streamPlanningWithUsage(String userInput, Long userId,
                                                        String sessionId,
                                                        BiConsumer<String, String> nodeThinking,
                                                        Consumer<String> tokenSink,
                                                        TurnCancellation cancellation) throws Exception {
        return streamExecutor.streamPlanningWithUsage(
                supervisor, userInput, userId, sessionId, nodeThinking, tokenSink, cancellation);
    }

    /** T-5c：resumeSeed 非空=同键重试细粒度续跑（框架 Map 入口种子化）。 */
    public StreamPlanningResult streamPlanningWithUsage(String userInput, Long userId,
                                                        String sessionId,
                                                        BiConsumer<String, String> nodeThinking,
                                                        Consumer<String> tokenSink,
                                                        TurnCancellation cancellation,
                                                        java.util.Map<String, String> resumeSeed) throws Exception {
        return streamExecutor.streamPlanningWithUsage(
                supervisor, userInput, userId, sessionId, nodeThinking, tokenSink, cancellation,
                resumeSeed);
    }

    /** M6-18：图流规划结果 
 M8-9：同 {@link PlanningResult}，图流路径附带 routePlanJson */
    public record StreamPlanningResult(String answer, long totalTokens, boolean fallback,
                                       String routePlanJson, String budgetJson) {
        public StreamPlanningResult(String answer, long totalTokens, boolean fallback) {
            this(answer, totalTokens, fallback, null, null);
        }

        public StreamPlanningResult(String answer, long totalTokens, boolean fallback,
                                    String routePlanJson) {
            this(answer, totalTokens, fallback, routePlanJson, null);
        }
    }

    /** M6-58/T9：最终回答组装静态委托（实现已迁至 SupervisorResponseSupport，供同包测试复用）。 */
    static String buildFinalResponse(OverAllState state) {
        return com.travel.domain.agent.render.SupervisorResponseSupport.buildFinalResponse(state);
    }

    /**
     * 获取 SupervisorAgent 实例（供高级场景使用）
     

     * 获取偏好分析子 Agent
     

     * 获取景点筛选子 Agent
     

     * 获取路线编排子 Agent
     

     * 获取预算估算子 Agent
     */
}
