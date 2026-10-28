package com.agentic.framework.stream.cancellation;

import org.springframework.stereotype.Component;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * R8.1：轮次取消生命周期状态机（无状态 {@code @Component}）。CG-D1：自
 * framework-workflow/cancellation 迁入本模块（与 turn/state 持久化准入机同模块并存、
 * 语义异族各司其职）；消费面 ChatServiceImpl/StreamOrchestrationCoordinator 实接。
 *
 * <p>状态对应关系：{@link CancellationState#RUNNING}↔流执行中；{@link CancellationState#CANCEL_REQUESTED}↔stop
 * 广播已收；{@link CancellationState#RESUMED}↔ItineraryResumeCoordinator 续跑。合法迁移矩阵见
 * {@link #ALLOWED}，不接线不改 TurnCancellationRegistry / Redis 广播 / ResumeCoordinator
 * 任何现有代码。</p>
 */
@Component
public class CancellationTurnStateMachine {

    private static final Map<CancellationState, Set<CancellationState>> ALLOWED = Map.of(
            CancellationState.RUNNING, EnumSet.of(CancellationState.CANCEL_REQUESTED, CancellationState.COMPLETED, CancellationState.RESUMED),
            CancellationState.CANCEL_REQUESTED, EnumSet.of(CancellationState.CANCELLED, CancellationState.COMPLETED),
            CancellationState.CANCELLED, EnumSet.of(CancellationState.RESUMED),
            CancellationState.COMPLETED, EnumSet.noneOf(CancellationState.class),
            CancellationState.RESUMED, EnumSet.of(CancellationState.CANCEL_REQUESTED, CancellationState.COMPLETED));

    /**
     * 判断 from -> to 是否为合法迁移。
     */
    public boolean canTransition(CancellationState from, CancellationState to) {
        return ALLOWED.getOrDefault(from, EnumSet.noneOf(CancellationState.class)).contains(to);
    }

    /**
     * 断言 from -> to 为合法迁移，非法则抛 {@link IllegalStateException}。
     */
    public void assertTransition(CancellationState from, CancellationState to) {
        if (!canTransition(from, to)) {
            throw new IllegalStateException("非法轮次状态迁移: " + from + " -> " + to);
        }
    }
}
