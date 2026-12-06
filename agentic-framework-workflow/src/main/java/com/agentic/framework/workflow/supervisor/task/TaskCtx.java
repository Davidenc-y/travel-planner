package com.agentic.framework.workflow.supervisor.task;

import com.alibaba.cloud.ai.graph.RunnableConfig;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * CI-E1：组合面上下文——deadline/深度/取消注册表（键控并发，零 ThreadLocal；
 * R2：注册表经 ctx 流转）。中立纯 POJO 零 Spring 注解。
 * CJ-B1：收缩面——BudgetLease 占位（连同 tryAcquire）与 deadlineMs()/depth()/budgetLease()
 * 未用 getter 删除（全仓零外部消费实锚）；cancelAll()=宿主取消唯一入口。
 * CX-H8：取消标记（全树共享）——等待并发预算的叶据此及时退出，不再在取消后照常执行单元。
 */
public final class TaskCtx {

    private final String input;
    private final RunnableConfig parentConfig;
    private final long deadlineMs;      // E-157/CJ-B1：绝对墙钟期限（epoch ms）；0=未设=现行为
    private final int depth;            // E-155：>2 由组合组件构造方 fail-fast
    private final List<CompletableFuture<?>> cancelRegistry; // R2：E1 重载的 future 注册表注入面（可 null=现行为）
    /** CV-A8b（op3）：单元线程视图表（child() 传递同一实例=活共享，父 cancelAll 可中断子单元线程）。 */
    private final List<java.util.function.Supplier<Thread>> unitThreadViews;
    /** CW-A2a：叶完成点回调（null=旧行为；child()/withInput 透传）。 */
    private final java.util.function.BiConsumer<String, Object> unitResultSink;
    /** CW-A5：全树共享并发预算信号量（null=不限=扁平旧行为）。 */
    private final java.util.concurrent.Semaphore concurrencyGate;
    /** CX-H8：全树共享的取消标记（cancelAll() 置位；child()/with* 透传同一实例）。 */
    private final java.util.concurrent.atomic.AtomicBoolean cancelled;

    public TaskCtx(String input, RunnableConfig parentConfig, long deadlineMs, int depth,
                   List<CompletableFuture<?>> cancelRegistry) {
        this(input, parentConfig, deadlineMs, depth, cancelRegistry,
                new java.util.concurrent.CopyOnWriteArrayList<>(), null, null,
                new java.util.concurrent.atomic.AtomicBoolean());
    }

    /** CV-A8b / CW-A2a / CW-A5 / CX-H8：视图表、回调、并发预算与取消标记注入构造（父子活共享同一实例）。 */
    private TaskCtx(String input, RunnableConfig parentConfig, long deadlineMs, int depth,
                    List<CompletableFuture<?>> cancelRegistry,
                    List<java.util.function.Supplier<Thread>> unitThreadViews,
                    java.util.function.BiConsumer<String, Object> unitResultSink,
                    java.util.concurrent.Semaphore concurrencyGate,
                    java.util.concurrent.atomic.AtomicBoolean cancelled) {
        if (deadlineMs < 0) {
            throw new IllegalArgumentException("CI-E1: deadlineMs must be >= 0");
        }
        if (depth < 0) {
            throw new IllegalArgumentException("CI-E1: depth must be >= 0");
        }
        this.input = input;
        this.parentConfig = parentConfig;
        this.deadlineMs = deadlineMs;
        this.depth = depth;
        this.cancelRegistry = cancelRegistry;
        this.unitThreadViews = unitThreadViews;
        this.unitResultSink = unitResultSink;
        this.concurrencyGate = concurrencyGate;
        this.cancelled = cancelled;
    }

    public String input() {
        return input;
    }

    public RunnableConfig parentConfig() {
        return parentConfig;
    }

    public List<CompletableFuture<?>> registry() {
        return cancelRegistry;
    }

    /** 距 deadline 余量（0 时=Long.MAX_VALUE 语义，供 executor 重载 deadlineMs 形参）。 */
    public long remainingMs() {
        if (deadlineMs <= 0) {
            return 0L; // 未设=现行为（executor 重载委托既有 run）
        }
        return Math.max(1, deadlineMs - System.currentTimeMillis());
    }

    /** CK-B5（单源复活）：深度读取面——ParallelTask.execute 校验 ctx.depth==myDepth 消费。 */
    public int depth() {
        return depth;
    }

    /** E-155：子上下文（depth+1，同注册表同 deadline；CV-A8b：同单元线程视图表；CW-A2a/A5：透传 sink 与并发预算）。 */
    public TaskCtx child() {
        return new TaskCtx(input, parentConfig, deadlineMs, depth + 1, cancelRegistry,
                unitThreadViews, unitResultSink, concurrencyGate, cancelled);
    }

    /** CW-A2a：注入叶完成点回调（返回新实例；注册表/视图/deadline/深度/并发预算共享）。 */
    public TaskCtx withUnitResultSink(java.util.function.BiConsumer<String, Object> sink) {
        return new TaskCtx(input, parentConfig, deadlineMs, depth, cancelRegistry,
                unitThreadViews, sink, concurrencyGate, cancelled);
    }

    /** CW-A3：同上下文换输入（尾链/预算重试的"增强输入"演进面复用叶协议）。 */
    public TaskCtx withInput(String nextInput) {
        return new TaskCtx(java.util.Objects.requireNonNull(nextInput, "input"), parentConfig, deadlineMs, depth,
                cancelRegistry, unitThreadViews, unitResultSink, concurrencyGate, cancelled);
    }

    /** CW-A5：注入全树共享并发预算（maxConcurrency<=0 返回 this=不限）。 */
    public TaskCtx withConcurrency(int maxConcurrency) {
        if (maxConcurrency <= 0) {
            return this;
        }
        return new TaskCtx(input, parentConfig, deadlineMs, depth, cancelRegistry,
                unitThreadViews, unitResultSink, new java.util.concurrent.Semaphore(maxConcurrency, true), cancelled);
    }

    /** CW-A5：并发预算信号量读取面（可 null）。 */
    public java.util.concurrent.Semaphore concurrencyGate() {
        return concurrencyGate;
    }

    /** CW-A2a：叶完成点回调读取面（可 null）。 */
    public java.util.function.BiConsumer<String, Object> unitResultSink() {
        return unitResultSink;
    }

    /** CV-A8b（op3）：单元线程视图表（共享活列表——ParallelPreExecutor 提交面自注册）。 */
    public List<java.util.function.Supplier<Thread>> unitThreadViews() {
        return unitThreadViews;
    }

    /** CX-H8：全树是否已被取消（cancelAll() 置位；child()/with* 共享同一标记）。 */
    public boolean isCancelled() {
        return cancelled.get();
    }

    /** E3 cancel-on-interrupt 面：对注册表全量 cancel(true)（registry=null 时 no-op）。
     *  CJ-B1：宿主取消唯一入口——SupervisorGraphExecutor 内联取消循环已收敛至此。
     *  CX-H8：先置取消标记——正在等待并发预算的叶据此退出（见 LeafTask）。 */
    public void cancelAll() {
        cancelled.set(true);
        if (cancelRegistry != null) {
            for (CompletableFuture<?> f : new ArrayList<>(cancelRegistry)) {
                f.cancel(true);
            }
        }
        // CV-A8b（op3）：同时中断单元线程（future.cancel 不打断运行线程=中断传播缺口；
        // 现视图中断即时生效）
        for (java.util.function.Supplier<Thread> view : unitThreadViews) {
            Thread t = view.get();
            if (t != null) {
                t.interrupt();
            }
        }
    }
}
