package com.agentic.framework.workflow.supervisor.task;

import com.agentic.framework.workflow.supervisor.ParallelPreExecutor;

import java.util.List;

/**
 * CI-E1：并行组合=平行 fan-out（委托 ParallelPreExecutor，锚=[ParallelPreExec] units=N；
 * 深度校验在构造器 fail-fast——R2）。
 */
public final class ParallelTask implements TaskComponent {

    private final List<ParallelPreExecutor.Unit> units;
    private final int myDepth;

    public ParallelTask(List<ParallelPreExecutor.Unit> units, int myDepth) {
        if (myDepth > 2) {
            // E-155：构造期拒绝（禁运行期）——组合深度守卫
            throw new IllegalStateException("CI-E1/E-155 composite depth>2");
        }
        this.units = List.copyOf(java.util.Objects.requireNonNull(units, "units"));
        this.myDepth = myDepth;
    }

    public int myDepth() {
        return myDepth;
    }

    @Override
    public ParallelPreExecutor.Outcome execute(TaskCtx ctx) {
        if (units.isEmpty()) {
            return ParallelPreExecutor.Outcome.EMPTY;
        }
        return ParallelPreExecutor.run(units, ctx.input(), ctx.parentConfig(),
                ctx.remainingMs(), ctx.registry());
    }
}
