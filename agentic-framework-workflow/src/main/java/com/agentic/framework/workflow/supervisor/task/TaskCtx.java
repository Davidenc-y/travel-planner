package com.agentic.framework.workflow.supervisor.task;

import com.alibaba.cloud.ai.graph.RunnableConfig;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * CI-E1：组合面上下文——deadline/深度/取消注册表/预算租约占位（键控并发，零 ThreadLocal；
 * R2：注册表经 ctx 流转）。中立纯 POJO 零 Spring 注解。
 */
public final class TaskCtx {

    /** CI-E1：预算租约占位（no-op；全额子树语义后续批，01§5.3 修订 R1 维持不实施）。 */
    public interface BudgetLease {
        BudgetLease UNLIMITED = (tokens) -> true;

        boolean tryAcquire(long tokens);
    }

    private final String input;
    private final RunnableConfig parentConfig;
    private final long deadlineMs;      // 绝对墙钟期限；0=未设=现行为
    private final int depth;            // E-155：>2 由组合组件构造方 fail-fast
    private final BudgetLease budgetLease;
    private final List<CompletableFuture<?>> cancelRegistry; // R2：E1 重载的 future 注册表注入面（可 null=现行为）

    public TaskCtx(String input, RunnableConfig parentConfig, long deadlineMs, int depth,
                   BudgetLease budgetLease, List<CompletableFuture<?>> cancelRegistry) {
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
        this.budgetLease = budgetLease == null ? BudgetLease.UNLIMITED : budgetLease;
        this.cancelRegistry = cancelRegistry;
    }

    public String input() {
        return input;
    }

    public RunnableConfig parentConfig() {
        return parentConfig;
    }

    public long deadlineMs() {
        return deadlineMs;
    }

    public int depth() {
        return depth;
    }

    public BudgetLease budgetLease() {
        return budgetLease;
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

    /** E-155：子上下文（depth+1，同租约同注册表同 deadline）。 */
    public TaskCtx child() {
        return new TaskCtx(input, parentConfig, deadlineMs, depth + 1, budgetLease, cancelRegistry);
    }

    /** E3 cancel-on-interrupt 面：对注册表全量 cancel(true)（registry=null 时 no-op）。 */
    public void cancelAll() {
        if (cancelRegistry != null) {
            for (CompletableFuture<?> f : new ArrayList<>(cancelRegistry)) {
                f.cancel(true);
            }
        }
    }
}
