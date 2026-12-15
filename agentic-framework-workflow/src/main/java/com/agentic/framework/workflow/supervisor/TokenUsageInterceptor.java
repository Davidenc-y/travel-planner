package com.agentic.framework.workflow.supervisor;

import org.springframework.beans.factory.ObjectProvider;
import com.alibaba.cloud.ai.graph.agent.interceptor.ModelCallHandler;
import com.alibaba.cloud.ai.graph.agent.interceptor.ModelInterceptor;
import com.alibaba.cloud.ai.graph.agent.interceptor.ModelRequest;
import com.alibaba.cloud.ai.graph.agent.interceptor.ModelResponse;
import com.agentic.framework.stream.cancellation.TurnCancellation;
import com.agentic.framework.stream.cancellation.registry.TurnCancellationRegistry;
import com.agentic.framework.stream.cancellation.TurnInterruptedException;
import lombok.extern.slf4j.Slf4j;
import com.agentic.framework.core.AgenticNamespace;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import reactor.core.publisher.Flux;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * F27：模型调用 token 用量采集拦截器。
 *
 * <p>注册在 SupervisorAgent 的 mainAgent 与 4 个子 Agent 上，位于
 * {@code AgentLlmNode} 调用链外层。每次 LLM 调用的真实用量只存在于
 * {@code ChatResponse.getMetadata().getUsage()}（DashScope 实证），拦截器在此累加
 * {@code totalTokens}。M6-22：同步响应走 {@code getChatResponse()} 分支；
 * 流式响应（supervisor.stream）的 {@code getMessage()} 为 {@code Flux<ChatResponse>}，
 * 对 Flux 做 side-effect 包装，在 {@code doOnComplete} 时按最后一个非空 Usage
 * （流式 chunk 为累计值）累加，语义与 F27 一致。</p>
 *
 * <p>按请求 ID 累加（{@link ConcurrentHashMap}）：请求 ID 经
 * {@code RunnableConfig} 的 metadata 传播（metadata 不可变且随子图配置复制，
 * graph-core 源码实证），不依赖线程局部性，支持并发请求隔离；未 begin() 的请求
 * （其它业务工作流）自动跳过，互不干扰。</p>
 */
@Slf4j
public class TokenUsageInterceptor extends ModelInterceptor {

    /**
     * RunnableConfig metadata 传递请求 ID 的键（BM-1b/E-100：ns 拼接（缺省 ns 字节等价性凭证由 Nacos 快照与退役规程承载）。
     */
    public static String requestIdKey() {
        return nsHolder().prefix() + "_request_id";
    }

    /**
     * M6-42：RunnableConfig metadata 中传递轮次取消 key（clientMessageId）的键。
     * 由宿主业务代理构造 config 时写入；拦截器据此查取消登记表，
     * 命中已取消则在发起下一次 LLM 调用前短路。（BM-1b：ns 拼接，宿主 ns 下
     * 逐字节等价旧字面量 {@code travel_turn_cancellation_key}。）
     */
    public static String turnCancellationKey() {
        return nsHolder().prefix() + "_turn_cancellation_key";
    }

    /** S-C2c：意图预算 token 门上限（RunnableConfig metadata；executor 按意图档写入；ns 拼接同上）。 */
    public static String budgetMaxTokensKey() {
        return nsHolder().prefix() + "_budget_max_tokens";
    }

    /** 单次请求模型调用次数上限（RunnableConfig metadata；与 token 门同机制：达到上限即置位绊线，
     *  后续调用短路）。防“模型循环调用工具不收口”这类单请求失控——token 门对便宜的小循环不敏感，次数门补这一面。 */
    public static String budgetMaxCallsKey() {
        return nsHolder().prefix() + "_budget_max_calls";
    }

    /**
     * 次数上限与图步上限的换算（executor 侧单源）：每个图步至多一次模型调用加一轮工具往返，
     * 再留一倍余量给并行子代理与重试，即 {@code maxSteps * 3}。{@code maxSteps <= 0} 表示不设门（0=不写上限）。
     */
    public static long modelCallsCapForSteps(int maxSteps) {
        return maxSteps <= 0 ? 0L : (long) maxSteps * 3L;
    }

    /**
     * BM-1b：进程内 ns 单源——首例 Bean 构造时播种（ns 对单 JVM 恒定，BL-1a 桥接语义同源）；
     * 未播种（纯单测直构本类之前）兜底 {@link AgenticNamespace#APP_FALLBACK}，运行时恒已播种。
     * 包内共享（ModelRouteInterceptor.modelKey 同族键复用单源）。
     */
    private static final AtomicReference<AgenticNamespace> NS_HOLDER = new AtomicReference<>();

    static AgenticNamespace nsHolder() {
        AgenticNamespace ns = NS_HOLDER.get();
        return ns != null ? ns : AgenticNamespace.of(AgenticNamespace.APP_FALLBACK);
    }

    private final ConcurrentMap<String, Long> totals = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Long> promptTotals = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Long> completionTotals = new ConcurrentHashMap<>();
    /** 按请求计数的模型调用次数（调用发起前 +1；与 totals 同生命周期，begin 置 0 / endAndGet 清除）。 */
    private final ConcurrentMap<String, Long> callTotals = new ConcurrentHashMap<>();
    /** BW-5④：begin 时间戳（孤儿惰性清扫依据，QuotaTripwire 同款 5min TTL/1024 阈值）。 */
    private final ConcurrentMap<String, Long> beginAt = new ConcurrentHashMap<>();

    private static final long ORPHAN_TTL_MILLIS = 5 * 60 * 1000L;
    private final TurnCancellationRegistry cancellationRegistry;

    /** S-C2c：预算超限 trip 既有 QuotaShortCircuit wire（optional 注入，null=门关闭） */
    private final ObjectProvider<QuotaTripwire> quotaTripwireProvider;

    /** BM-1b：构造时播种进程内 ns 单源（metadata 四键 ns 拼接的唯一种子点）。 */
    public TokenUsageInterceptor(TurnCancellationRegistry cancellationRegistry, Environment environment,
                                 ObjectProvider<QuotaTripwire> quotaTripwireProvider) {
        this.cancellationRegistry = cancellationRegistry;
        this.quotaTripwireProvider = quotaTripwireProvider;
        NS_HOLDER.compareAndSet(null, AgenticNamespace.of(AgenticNamespace.resolve(environment)));
    }

    @Override
    public String getName() {
        return "tokenUsageInterceptor";
    }

    /** 开启一次请求的 token 累计。 */
    public void begin(String requestId) {
        totals.put(requestId, 0L);
        promptTotals.put(requestId, 0L);
        completionTotals.put(requestId, 0L);
        callTotals.put(requestId, 0L);
        beginAt.put(requestId, System.currentTimeMillis());
        evictOrphansIfLarge();
    }

    /** BW-5④：惰性清扫孤儿（begin 后未 endAndGet 的残留，>5min 且条目多时扫描）。 */
    private void evictOrphansIfLarge() {
        if (beginAt.size() <= 1024) {
            return;
        }
        long now = System.currentTimeMillis();
        beginAt.entrySet().removeIf(e -> {
            if (now - e.getValue() >= ORPHAN_TTL_MILLIS) {
                totals.remove(e.getKey());
                promptTotals.remove(e.getKey());
                completionTotals.remove(e.getKey());
                callTotals.remove(e.getKey());
                return true;
            }
            return false;
        });
    }

    /** 结束请求并返回累计的 totalTokens；重复调用返回 0。 */
    public long endAndGet(String requestId) {
        beginAt.remove(requestId);
        Long value = totals.remove(requestId);
        promptTotals.remove(requestId);
        completionTotals.remove(requestId);
        callTotals.remove(requestId);
        return value != null ? value : 0L;
    }

    /**
     * F89：取出但不清理（供追溯在服务结束时读取 prompt/completion/total）。
     *
     * @return long[]{prompt, completion, total}
     */
    public long[] peek(String requestId) {
        return new long[]{
                promptTotals.getOrDefault(requestId, 0L),
                completionTotals.getOrDefault(requestId, 0L),
                totals.getOrDefault(requestId, 0L),
        };
    }

    /** 本次请求已发起的模型调用次数（含尚未返回的调用）；未 begin 的请求返回 0。 */
    public long peekCalls(String requestId) {
        return callTotals.getOrDefault(requestId, 0L);
    }

    @Override
    public ModelResponse interceptModel(ModelRequest request, ModelCallHandler handler) {
        // M6-42：取消短路——图内下一次 LLM 调用前检查登记表；
        // 无 key / 未登记（其它业务使用者）跳过，行为不变。
        TurnCancellation cancellation = cancellationOf(request);
        if (cancellation != null && cancellation.isCancelled()) {
            throw new TurnInterruptedException("轮次已中断");
        }
        String requestId = requestIdOf(request);
        if (requestId != null) {
            // 调用发起前计数（失败的调用也占一次名额——循环失控时失败同样在烧钱）
            callTotals.computeIfPresent(requestId, (k, current) -> current + 1L);
        }
        ModelResponse response = handler.call(request);
        if (response == null) {
            return response;
        }
        if (requestId == null) {
            return response;
        }

        // 非流式：现有 F27 逻辑（getChatResponse() 携带完整 Usage）
        if (response.getChatResponse() != null) {
            accumulate(requestId, response.getChatResponse().getMetadata().getUsage());
            enforceBudget(request, requestId);
            return response;
        }

        // M6-22 流式：getMessage() 为 Flux<ChatResponse>，取最后一个非空 Usage（累计值）
        Object message = response.getMessage();
        if (message instanceof Flux<?> flux) {
            AtomicReference<Usage> lastUsage = new AtomicReference<>();
            Flux<?> tapped = flux
                    .doOnNext(chunk -> captureLastUsage(chunk, lastUsage))
                    .doOnComplete(() -> {
                        accumulate(requestId, lastUsage.get());
                        enforceBudget(request, requestId);
                    })
                    // 失败收尾同样过门：失败调用没有 Usage，但次数已计——循环里连续失败也要能被次数门拦下
                    .doOnError(err -> enforceBudget(request, requestId));
            return new ModelResponse(tapped);
        }
        return response;
    }

    /** 从 ModelRequest.context（= RunnableConfig metadata 拷贝）取请求 ID；缺失返回 null。 */
    private static String requestIdOf(ModelRequest request) {
        if (request.getContext() == null) {
            return null;
        }
        Object rid = request.getContext().get(requestIdKey());
        return rid instanceof String s && !s.isBlank() ? s : null;
    }

    /**
     * S-C2c：意图预算门——累计 token 超过 metadata 上限（executor 按意图档写入），或模型调用次数
     * 达到 metadata 次数上限时，trip 既有 QuotaShortCircuit wire（后续模型调用短路，超限语义=额度类）；
     * 不再新增日志前缀。无 tripwire/无上限 一律静默跳过（关闭态等价）。
     */
    private void enforceBudget(ModelRequest request, String requestId) {
        QuotaTripwire tripwire = quotaTripwireProvider == null ? null : quotaTripwireProvider.getIfAvailable();
        if (tripwire == null || request.getContext() == null) {
            return;
        }
        Object cap = request.getContext().get(budgetMaxTokensKey());
        Object maxCalls = request.getContext().get(budgetMaxCallsKey());
        boolean overTokens = cap instanceof Number number && number.longValue() > 0
                && peek(requestId)[2] > number.longValue();
        boolean overCalls = maxCalls instanceof Number limit && limit.longValue() > 0
                && peekCalls(requestId) >= limit.longValue();
        if (!overTokens && !overCalls) {
            return;
        }
        // CV-A4（A4b）：trip 作用域改从令牌实例取 clientMessageId（语义不变：
        // 轮次 scope 优先，缺失回退 requestId）
        Object turnInst = request.getContext().get(cancellationInstanceKey());
        String scope = (turnInst instanceof TurnCancellation tc
                && tc.clientMessageId() != null && !tc.clientMessageId().isBlank())
                ? tc.clientMessageId() : requestId;
        tripwire.trip(scope);
    }

    /** CV-A4（op3）：令牌实例元数据键（与 turnCancellationKey 同点写入；A4b 起成唯一通道）。 */
    public static String cancellationInstanceKey() {
        return "agentic.turn.cancellation";
    }

    /**
     * 从 ModelRequest.context（= RunnableConfig metadata 拷贝）解析取消令牌。
     * CV-A4（A4b）：仅直取令牌实例（E-188 身份随行；key 查表回退分支已删）。
     */
    private TurnCancellation cancellationOf(ModelRequest request) {
        if (request.getContext() == null) {
            return null;
        }
        Object instance = request.getContext().get(cancellationInstanceKey());
        return instance instanceof TurnCancellation cancellation ? cancellation : null;
    }

    /** 流式 chunk 侧写：只保留最后一个非空 Usage（DashScope 流式 usage 为累计值）。 */
    private static void captureLastUsage(Object chunk, AtomicReference<Usage> lastUsage) {
        try {
            if (chunk instanceof ChatResponse chatResponse
                    && chatResponse.getMetadata() != null) {
                Usage usage = chatResponse.getMetadata().getUsage();
                if (usage != null && usage.getTotalTokens() != null) {
                    lastUsage.set(usage);
                }
            }
        } catch (Exception e) {
            // side-effect 不允许抛出，避免破坏图流
            log.warn("流式 token 采集忽略异常: {}", e.getMessage());
        }
    }

    /** 按请求 ID 累加一次 LLM 调用的用量（同步/流式共用）。 */
    private void accumulate(String requestId, Usage usage) {
        if (usage == null || usage.getTotalTokens() == null) {
            return;
        }
        totals.computeIfPresent(requestId, (k, current) -> current + usage.getTotalTokens());
        if (usage.getPromptTokens() != null) {
            promptTotals.computeIfPresent(requestId, (k, current) -> current + usage.getPromptTokens());
        }
        if (usage.getCompletionTokens() != null) {
            completionTotals.computeIfPresent(requestId,
                    (k, current) -> current + usage.getCompletionTokens());
        }
    }
}
