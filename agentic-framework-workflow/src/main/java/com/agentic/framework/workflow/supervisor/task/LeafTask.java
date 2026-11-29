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

    @Override
    public ParallelPreExecutor.Outcome execute(TaskCtx ctx) {
        return ParallelPreExecutor.run(List.of(unit), ctx.input(), ctx.parentConfig(),
                ctx.remainingMs(), ctx.registry(), ctx.unitThreadViews());
    }
}
