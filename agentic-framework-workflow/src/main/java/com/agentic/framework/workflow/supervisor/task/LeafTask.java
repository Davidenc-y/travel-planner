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
            // CY-E5 op7：没有并发闸的路径原先不经过任何取消检查（带闸路径下方本就有）——
            // 已取消的树仍会把单元跑完；执行前先看取消标记
            if (ctx.isCancelled()) {
                throw new com.agentic.framework.stream.cancellation.TurnInterruptedException("leaf cancelled");
            }
            return runUnit(ctx);
        }
        try {
            // CX-H8：等待并发预算期间可被取消——原 acquire() 不可中断，取消后叶仍占着线程排队并照常执行单元；
            // 200ms 轮询等待与公平 acquire 等价（未取消时行为不变）
            while (!gate.tryAcquire(200, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                if (ctx.isCancelled()) {
                    throw new com.agentic.framework.stream.cancellation.TurnInterruptedException("composite gate cancelled");
                }
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new com.agentic.framework.stream.cancellation.TurnInterruptedException("composite gate interrupted");
        }
        if (ctx.isCancelled()) {
            gate.release();
            throw new com.agentic.framework.stream.cancellation.TurnInterruptedException("composite gate cancelled");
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
