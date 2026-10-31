package com.agentic.framework.workflow.supervisor.task;

import com.agentic.framework.workflow.supervisor.ParallelPreExecutor;

/**
 * CI-E1：图外编排组合面根（组合模式最小面，E-155：图外唯一入口；深度&gt;2 fail-fast）。
 * 实现并返回 outputKey→值（失败键进 Outcome.failures 语义沿 {@link ParallelPreExecutor}）。
 */
public interface TaskComponent {

    /** 执行并返回 outputKey→值（失败键进 Outcome.failures 语义沿 ParallelPreExecutor）。 */
    ParallelPreExecutor.Outcome execute(TaskCtx ctx);
}
