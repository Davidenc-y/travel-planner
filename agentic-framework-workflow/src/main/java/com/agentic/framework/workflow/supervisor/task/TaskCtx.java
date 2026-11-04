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
 */
public final class TaskCtx {

    private final String input;
    private final RunnableConfig parentConfig;
    private final long deadlineMs;      // E-157/CJ-B1：绝对墙钟期限（epoch ms）；0=未设=现行为
    private final int depth;            // E-155：>2 由组合组件构造方 fail-fast
    private final List<CompletableFuture<?>> cancelRegistry; // R2：E1 重载的 future 注册表注入面（可 null=现行为）

    public TaskCtx(String input, RunnableConfig parentConfig, long deadlineMs, int depth,
                   List<CompletableFuture<?>> cancelRegistry) {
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

    /** E-155：子上下文（depth+1，同注册表同 deadline）。 */
    public TaskCtx child() {
        return new TaskCtx(input, parentConfig, deadlineMs, depth + 1, cancelRegistry);
    }

    /** E3 cancel-on-interrupt 面：对注册表全量 cancel(true)（registry=null 时 no-op）。
     *  CJ-B1：宿主取消唯一入口——SupervisorGraphExecutor 内联取消循环已收敛至此。 */
    public void cancelAll() {
        if (cancelRegistry != null) {
            for (CompletableFuture<?> f : new ArrayList<>(cancelRegistry)) {
                f.cancel(true);
            }
        }
    }
}
