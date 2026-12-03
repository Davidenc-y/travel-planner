package com.agentic.framework.workflow.supervisor.task;

import com.agentic.framework.workflow.supervisor.ParallelPreExecutor;

import java.util.List;

/**
 * CI-E1：叶=单预执行单元（缺员补跑通道复用：日志锚 units=1 与现行单补跑语义一致由 E2 对照）。
 */
public final class LeafTask implements TaskComponent {

    private final ParallelPreExecutor.Unit unit;

    public LeafTask(ParallelPreExecutor.Unit unit) {
        this.unit = java.util.Objects.requireNonNull(unit, "unit");
    }

    /** CW-A2b：单元只读视图（供 TaskVisitor 构造期重复 outputKey 校验）。 */
    public ParallelPreExecutor.Unit unit() {
        return unit;
    }

    @Override
    public ParallelPreExecutor.Outcome execute(TaskCtx ctx) {
        java.util.concurrent.Semaphore gate = ctx.concurrencyGate(); // CW-A5：全树共享并发预算（null=不限=扁平时行为等价）
        if (gate == null) {
            return runUnit(ctx);
        }
        try {
            gate.acquire();
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new com.agentic.framework.stream.cancellation.TurnInterruptedException("composite gate interrupted");
        }
        try {
            return runUnit(ctx);
        } finally {
            gate.release();
        }
    }

    private ParallelPreExecutor.Outcome runUnit(TaskCtx ctx) {
        try {
            return ParallelPreExecutor.run(List.of(unit), ctx.input(), ctx.parentConfig(),
                    ctx.remainingMs(), ctx.registry(), ctx.unitThreadViews(), ctx.unitResultSink());
        } catch (RuntimeException e) {
            Throwable root = com.agentic.framework.workflow.supervisor.ReactiveBlockSupport.findRootCause(e);
            if (root instanceof java.util.concurrent.CancellationException) {
                throw new com.agentic.framework.stream.cancellation.TurnInterruptedException("leaf cancelled");
            }
            throw e;
        }
    }
}
