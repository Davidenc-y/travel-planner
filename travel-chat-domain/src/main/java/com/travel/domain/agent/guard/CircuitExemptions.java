package com.travel.domain.agent.guard;
import com.travel.domain.agent.executors.SupervisorGraphExecutor;
import com.travel.domain.agent.executors.SupervisorStreamExecutor;
import com.travel.domain.agent.executors.AbstractSupervisorExecutor;
import com.travel.domain.agent.executors.DirectAnswerExecutor;
import com.travel.domain.agent.executors.StreamRouteSupport;
import com.travel.domain.agent.render.SupervisorResponseFormatter;
import com.travel.domain.agent.render.TravelSupervisorResponseRenderer;
import com.travel.domain.agent.render.SupervisorResponseSupport;
import com.travel.domain.agent.render.SectionLabels;
import com.travel.domain.agent.guard.QuotaShortCircuitInterceptor;
import com.travel.domain.agent.guard.RateLimitDegradeInterceptor;
import com.travel.domain.agent.support.PlanningHeuristics;
import com.travel.domain.agent.support.DestinationContext;
import com.travel.domain.agent.support.DoneKeys;
import com.agentic.framework.core.content.UserFence;
import com.travel.domain.agent.support.DegradeMarkers;
import com.travel.domain.agent.TravelSupervisorAgent;
import com.travel.domain.agent.AbstractReactSubAgent;

import com.agentic.framework.gateway.guard.LLMBudgetGuard.LLMBudgetExceededException;
import com.agentic.framework.stream.cancellation.TurnInterruptedException;

/**
 * CL-A1：熔断计次豁免谓词（三执行器共用小工具）。
 *
 * <p>背景：framework-core {@code CircuitBreaker.call} 原形态对 supplier 抛出的任何异常
 * 无差别计次；但预算触顶（{@link LLMBudgetExceededException}）与用户主动取消
 * （{@link TurnInterruptedException}）属调用方条件性拒绝，≠被保护目标故障——
 * 预算风暴后误熔断 OPEN 导致整小时降级（E2E 第二轮 0.0 级联根因）。</p>
 *
 * <p>v1.2 注记：图执行路径异常常被包装（future.join→CompletionException、Reactor 包装等），
 * 豁免判定必须走 cause 链遍历（depth≤12，同 ModelCircuitGuard.shouldCountFailure 形态），
 * 禁只判顶层类型。判定方向为"豁免"（调用方传 {@code e -> !exemptFromCircuit(e)} 作 countFailure）。</p>
 */
public final class CircuitExemptions {

    private CircuitExemptions() {
    }

    /** 预算拒绝/用户取消沿 cause 链命中即豁免（不计熔断失败）。 */
    public static boolean exemptFromCircuit(Throwable e) {
        Throwable cur = e;
        int depth = 0;
        while (cur != null && depth < 12) {
            if (cur instanceof LLMBudgetExceededException || cur instanceof TurnInterruptedException) {
                return true;
            }
            cur = cur.getCause();
            depth++;
        }
        return false;
    }
}
