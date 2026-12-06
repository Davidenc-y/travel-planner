package com.agentic.framework.workflow.supervisor;

import com.agentic.framework.stream.cancellation.TurnInterruptedException;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.RunnableConfig;
import com.alibaba.cloud.ai.graph.agent.Agent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;

/**
 * BZ-1（vendor 缺陷业务层绕行）：无依赖子 Agent 并行预执行原语（框架中立）。
 *
 * <p>背景（BY 批审计实弹锚定）：vendor ConditionalParallelNode 的并行分支合并存在
 * 双面缺陷——outputKey 值经 KeyStrategy 注册可达父态，但子 Agent 追加的 messages
 * 在分支谱系合并时丢失（M20-2 家族），supervisor 主代理消息视图盲视已完成输出，
 * 盲重派循环直至递归上限。本原语将"并行"从 vendor 图内 ConditionalParallelNode
 * 移到图外：宿主在 invoke 图之前并行直调各无依赖子 Agent（{@link Agent#invoke(
 * String, RunnableConfig)} 公开面），把各 outputKey 值与末条 AssistantMessage 收集
 * 为父态 delta；注入后主代理在图内首路由即可见全部并行产物，剩余节点走 vendor
 * 串行路径（久经验证）。</p>
 *
 * <p>中立性：仅依赖 vendor Agent/OverAllState/RunnableConfig 与 spring-ai Message
 * 抽象，零业务名词零业务键；单元（name/outputKey/agent）由宿主注入。失败语义：
 * 单单元异常仅记入 failures 不注入该单元（图内该节点正常串行执行，DedupSubAgentHook
 * 因 outputKey 缺席不短路）——自然降级，无整批失败。</p>
 */
@Slf4j
public final class ParallelPreExecutor {

    private ParallelPreExecutor() {
    }

    /** 预执行单元：name（观测用）/ outputKey（父态注入键）/ agent（直调目标）。 */
    public record Unit(String name, String outputKey, Agent agent) {
        public Unit {
            java.util.Objects.requireNonNull(name, "name");
            java.util.Objects.requireNonNull(outputKey, "outputKey");
            java.util.Objects.requireNonNull(agent, "agent");
        }
    }

    /** 预执行产物：values（outputKey→值）/ messages（各单元末条 AssistantMessage，注入时经 APPEND 策略入谱系）/ failures（name→错误摘要）。 */
    public record Outcome(Map<String, Object> values, List<AssistantMessage> messages,
                          Map<String, String> failures) {
        /** CI-E1：空产物（task/ 组合面跨包复用；保持不可变零例）。 */
        public static final Outcome EMPTY = new Outcome(Map.of(), List.of(), Map.of());
    }

    /** 直调面（测试可替换缝；生产=agent.invoke）。 */
    @FunctionalInterface
    public interface Invoker extends BiFunction<Unit, RunnableConfig, Optional<OverAllState>> {
    }

    /** 生产入口：每单元独立虚拟线程并行直调；config 基于宿主 config 拷贝（metadata 继承：业务上下文元数据）+ 唯一 threadId。 */
    public static Outcome run(List<Unit> units, String input, RunnableConfig parentConfig) {
        return run(units, input, parentConfig,
                (unit, cfg) -> invokeSafely(unit, input, cfg));
    }

    /** 全参入口（测试缝）：并行编排 + 产物提取 + 失败隔离。 */
    static Outcome run(List<Unit> units, String input, RunnableConfig parentConfig, Invoker invoker) {
        if (units == null || units.isEmpty() || input == null || input.isBlank()) {
            return Outcome.EMPTY;
        }
        List<CompletableFuture<Map<String, Object>>> futures = units.stream()
                .map(unit -> CompletableFuture.supplyAsync(
                        () -> executeUnit(unit, parentConfig, invoker, false),
                        ExecutorsHolder.EXECUTOR))
                .toList();
        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();

        Map<String, Object> values = new LinkedHashMap<>();
        List<AssistantMessage> messages = new ArrayList<>();
        Map<String, String> failures = new HashMap<>();
        for (int i = 0; i < units.size(); i++) {
            Map<String, Object> result = futures.get(i).join();
            Unit unit = units.get(i);
            if (result.containsKey("__error__")) {
                failures.put(unit.name(), String.valueOf(result.get("__error__")));
                continue;
            }
            Object value = result.get("value");
            if (value != null) {
                values.put(unit.outputKey(), value);
            }
            AssistantMessage message = (AssistantMessage) result.get("message");
            if (message != null) {
                messages.add(message);
            }
        }
        log.info("[ParallelPreExec] units={} produced={} messages={} failures={}",
                units.size(), values.keySet(), messages.size(), failures.keySet());
        return new Outcome(values, List.copyOf(messages), Map.copyOf(failures));
    }

    /** CI-E1：deadline+注册表形入口（deadlineMs=0 且 registry=null = 现行为逐字节等价，直接委托既有 run）。
     * deadlineMs&gt;0：逐单元 future.orTimeout(剩余) 并 handle 包装超时为 __error__("deadline:name")，
     *   其余单元照常收集（超时不整批失败，沿"自然降级"语义）。
     * registry!=null：原始 future 全量注册入 registry（List&lt;CompletableFuture&lt;?&gt;&gt; 注入面），
     *   供外层 TurnCancellation 检出时 cancel(true) 全量（修"取消断链=单元烧到墙钟"现役缺口，
     *   E-155/四硬规则#1 对齐）；join 抛出（外层中断）时本方法内也先 cancel(true) 全量再传播。 */
    public static Outcome run(List<Unit> units, String input, RunnableConfig parentConfig,
                              long deadlineMs, List<CompletableFuture<?>> registry) {
        return run(units, input, parentConfig, deadlineMs, registry, null);
    }

    /** CV-A8b（op3）：单元线程视图形入口——views 非空时提交面注册真单元线程
     *  （TaskCtx.cancelAll 中断面；ParallelTask→LeafTask→本方法贯通）。 */
    public static Outcome run(List<Unit> units, String input, RunnableConfig parentConfig,
                              long deadlineMs, List<CompletableFuture<?>> registry,
                              List<java.util.function.Supplier<Thread>> unitThreadViews) {
        return run(units, input, parentConfig, deadlineMs, registry, unitThreadViews, null);
    }

    /** CW-A2a：叶完成点回调形入口——resultSink 非空时，每个单元成功完成即回调 (outputKey, value)
     *  （早于超时包装与 allOf join；失败单元不回调；回调抛出的 RuntimeException 被吞=观测面不阻断主链）。 */
    public static Outcome run(List<Unit> units, String input, RunnableConfig parentConfig,
                              long deadlineMs, List<CompletableFuture<?>> registry,
                              List<java.util.function.Supplier<Thread>> unitThreadViews,
                              java.util.function.BiConsumer<String, Object> resultSink) {
        if (resultSink == null && deadlineMs <= 0 && registry == null
                && (unitThreadViews == null || unitThreadViews.isEmpty())) {
            return run(units, input, parentConfig);
        }
        if (units == null || units.isEmpty() || input == null || input.isBlank()) {
            return Outcome.EMPTY;
        }
        Invoker invoker = (unit, cfg) -> invokeSafely(unit, input, cfg);
        // CX-H8：按单元序保留线程引用（deadline 触发时据此中断仍在运行的单元线程；顺序流=与 units 逐位对齐）
        List<java.util.concurrent.atomic.AtomicReference<Thread>> unitThreads = new ArrayList<>(units.size());
        List<CompletableFuture<Map<String, Object>>> futures = units.stream()
                .map(unit -> {
                    // CV-A8b（op3）：提交面注册真单元线程（ExecutorsHolder worker=单元睡眠/运行线程）
                    java.util.concurrent.atomic.AtomicReference<Thread> unitThread =
                            new java.util.concurrent.atomic.AtomicReference<>();
                    unitThreads.add(unitThread);
                    if (unitThreadViews != null) {
                        unitThreadViews.add(unitThread::get);
                    }
                    return CompletableFuture.supplyAsync(() -> {
                        unitThread.set(Thread.currentThread());
                        return executeUnit(unit, parentConfig, invoker, true); // CM-A5：5 参路径中断重抛
                    }, ExecutorsHolder.EXECUTOR);
                })
                .toList();
        if (registry != null) {
            registry.addAll(futures);
        }
        List<CompletableFuture<Map<String, Object>>> observed = new ArrayList<>(futures.size());
        for (int i = 0; i < futures.size(); i++) {
            Unit unit = units.get(i);
            CompletableFuture<Map<String, Object>> raw = futures.get(i);
            observed.add(resultSink == null ? raw : raw.thenApply(r -> {
                if (r != null && !r.containsKey("__error__")) {
                    Object v = r.get("value");
                    if (v != null) {
                        try {
                            resultSink.accept(unit.outputKey(), v);
                        } catch (RuntimeException ignore) {
                            // 观测面：回调异常不影响单元结果
                        }
                    }
                }
                return r;
            }));
        }
        long deadline = deadlineMs > 0 ? System.currentTimeMillis() + deadlineMs : 0L;
        List<CompletableFuture<Map<String, Object>>> wrapped = new ArrayList<>(observed.size());
        for (int i = 0; i < units.size(); i++) {
            Unit unit = units.get(i);
            CompletableFuture<Map<String, Object>> f = observed.get(i);
            CompletableFuture<Map<String, Object>> raw = futures.get(i);
            java.util.concurrent.atomic.AtomicReference<Thread> unitThread = unitThreads.get(i);
            if (deadline > 0) {
                long remaining = Math.max(1, deadline - System.currentTimeMillis());
                f = f.orTimeout(remaining, TimeUnit.MILLISECONDS).handle((r, ex) -> {
                    if (ex == null) {
                        return r;
                    }
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    // CM-A5 + CW 审计修复：中断/取消根因在 wrap 层同样重抛（防 deadline 路径把取消吞成 __error__）
                    Throwable root = ReactiveBlockSupport.findRootCause(cause);
                    if (root instanceof TurnInterruptedException tie) {
                        throw tie;
                    }
                    if (root instanceof java.util.concurrent.CancellationException) {
                        throw new TurnInterruptedException("parallel unit cancelled");
                    }
                    Map<String, Object> out = new HashMap<>();
                    if (cause instanceof java.util.concurrent.TimeoutException) {
                        // CX-H8：deadline 触发时取消底层单元并中断其线程
                        //（原仅置 __error__，超时单元继续占用执行器直到自行结束；__error__ 载荷不变）
                        raw.cancel(true);
                        Thread t = unitThread.get();
                        if (t != null) {
                            t.interrupt();
                        }
                        out.put("__error__", "deadline:" + unit.name());
                    } else {
                        out.put("__error__", cause.getClass().getSimpleName() + ": " + cause.getMessage());
                    }
                    return out;
                });
            }
            wrapped.add(f);
        }
        try {
            CompletableFuture.allOf(wrapped.toArray(new CompletableFuture[0])).join();
        } catch (RuntimeException e) {
            // 外层中断等 join 抛出：先 cancel(true) 全量原始 future（断链止损）再传播
            for (CompletableFuture<Map<String, Object>> f : futures) {
                f.cancel(true);
            }
            // CM-A5 + CW 审计修复：中断/取消根因解包重抛（join 的 CompletionException/CancellationException 归一为 TIE）
            Throwable root = ReactiveBlockSupport.findRootCause(e);
            if (root instanceof TurnInterruptedException tie) {
                throw tie;
            }
            if (root instanceof java.util.concurrent.CancellationException) {
                throw new TurnInterruptedException("parallel pre-exec cancelled");
            }
            throw e;
        }
        Map<String, Object> values = new LinkedHashMap<>();
        List<AssistantMessage> messages = new ArrayList<>();
        Map<String, String> failures = new HashMap<>();
        for (int i = 0; i < units.size(); i++) {
            Map<String, Object> result = wrapped.get(i).join();
            Unit unit = units.get(i);
            if (result.containsKey("__error__")) {
                failures.put(unit.name(), String.valueOf(result.get("__error__")));
                continue;
            }
            Object value = result.get("value");
            if (value != null) {
                values.put(unit.outputKey(), value);
            }
            AssistantMessage message = (AssistantMessage) result.get("message");
            if (message != null) {
                messages.add(message);
            }
        }
        log.info("[ParallelPreExec] units={} produced={} messages={} failures={}",
                units.size(), values.keySet(), messages.size(), failures.keySet());
        return new Outcome(values, List.copyOf(messages), Map.copyOf(failures));
    }

    /** CM-A5：rethrowInterrupt=true（5 参 run）时中断根因重抛而非记失败；false（3 参路径）=字节不变。 */
    private static Map<String, Object> executeUnit(Unit unit, RunnableConfig parentConfig, Invoker invoker,
                                                   boolean rethrowInterrupt) {
        Map<String, Object> out = new HashMap<>();
        try {
            RunnableConfig cfg = RunnableConfig.builder(parentConfig)
                    .threadId("ppx_" + unit.name() + "_" + UUID.randomUUID())
                    // CV-A8b（op4）：单元名入 metadata——SpanModelInterceptor 据此命名子任务 span
                    .addMetadata(com.agentic.framework.workflow.supervisor.SpanModelInterceptor.unitNameKey(),
                            unit.name())
                    .build();
            Optional<OverAllState> stateOpt = invoker.apply(unit, cfg);
            if (stateOpt.isEmpty()) {
                out.put("__error__", "empty state");
                return out;
            }
            OverAllState state = stateOpt.get();
            out.put("value", state.value(unit.outputKey()).orElse(null));
            out.put("message", lastAssistantMessage(state));
        } catch (Exception e) {
            if (rethrowInterrupt
                    && ReactiveBlockSupport.findRootCause(e) instanceof TurnInterruptedException tie) {
                log.warn("[ParallelPreExec] unit={} interrupt-root cause rethrown; "
                        + "out-of-graph serial rerun suppressed", unit.name());
                throw tie;
            }
            log.warn("[ParallelPreExec] unit={} failed (degrade to in-graph serial): {}",
                    unit.name(), e.getMessage());
            out.put("__error__", e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        return out;
    }

    private static Optional<OverAllState> invokeSafely(Unit unit, String input, RunnableConfig cfg) {
        try {
            return unit.agent().invoke(input, cfg);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** 子图终态末条 AssistantMessage（=该单元输出正文，注入父态 messages 谱系）。 */
    static AssistantMessage lastAssistantMessage(OverAllState state) {
        Object raw = state.value("messages").orElse(null);
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            return null;
        }
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i) instanceof AssistantMessage am && am.getText() != null && !am.getText().isBlank()) {
                return am;
            }
        }
        return null;
    }

    /** 虚拟线程执行器（E-87：经 AgenticExecutors.createVirtual 统一注册纳管；生命周期跟随进程）。 */
    private static final class ExecutorsHolder {
        static final java.util.concurrent.ExecutorService EXECUTOR =
                com.agentic.framework.core.exec.AgenticExecutors.createVirtual("parallel-preexec");
    }
}
