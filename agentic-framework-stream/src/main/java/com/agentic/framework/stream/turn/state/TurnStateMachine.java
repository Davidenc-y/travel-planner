package com.agentic.framework.stream.turn.state;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * BU-8：轮次状态机（纯逻辑零 IO）——状态表+转移守卫+断点跳步泛化。
 *
 * <p>状态表（guard 合法迁移）：ABSENT→PENDING（登记）；PENDING→COMPLETED（收口）；
 * PENDING→FAILED（失败登记）；FAILED→PENDING（复用重跑）；PENDING→PENDING（占位收编
 * 幂等）。COMPLETED 为终态：任何出边拒绝（{@link TurnTransitionRejectedException}）。</p>
 *
 * <p>R4 边界：本类只产出 {@link TurnAdmission} 枚举与守卫判定——业务码
 * （40904/42904/重放文案）全部在业务侧翻译；断点跳步=「已完成步骤集」驱动的
 * 泛化计算（{@link #stepsToSkip}），不硬编码任何具体步骤序号。</p>
 */
public final class TurnStateMachine {

    private TurnStateMachine() {
    }

    /** 行状态字符串 → 枚举（null/空/未知 → ABSENT/FAILED 语义由调用方显式选择）。
     *  未知状态按保守口径映射 FAILED（可复用重跑），与既有"default 分支"语义对齐。 */
    public static TurnState stateOf(String raw) {
        if (raw == null || raw.isBlank()) {
            return TurnState.ABSENT;
        }
        return switch (raw) {
            case "PENDING" -> TurnState.PENDING;
            case "COMPLETED" -> TurnState.COMPLETED;
            case "FAILED" -> TurnState.FAILED;
            case "INTERRUPTED" -> TurnState.INTERRUPTED;   // CV-A3：显式中断态（行为等价：原 default 映射 FAILED，准入同为 RESUMED_FULL）
            default -> TurnState.FAILED;
        };
    }

    /** 准入判定：登记行状态+用户消息挂载位 → 准入枚举（纯函数）。
     *  PENDING+未挂用户消息=占位行收编路径（业务执行 FRESH 流程后回填）。 */
    public static TurnAdmission admit(TurnState state, boolean userMessageAttached) {
        return switch (state) {
            case ABSENT -> TurnAdmission.FRESH;
            case PENDING -> userMessageAttached
                    ? TurnAdmission.DUPLICATE_IN_FLIGHT
                    : TurnAdmission.FRESH;
            case FAILED, INTERRUPTED -> TurnAdmission.RESUMED_FULL;   // CV-A3：中断可恢复，准入同 FAILED
            case COMPLETED -> TurnAdmission.RESUMED_WITH_BREAKPOINT;
        };
    }

    /** 转移守卫：非法迁移抛 {@link TurnTransitionRejectedException}。 */
    public static void guard(TurnState from, TurnState to) {
        boolean legal = switch (from) {
            case ABSENT -> to == TurnState.PENDING;
            case PENDING -> to == TurnState.COMPLETED || to == TurnState.FAILED
                    || to == TurnState.PENDING;
            case FAILED, INTERRUPTED -> to == TurnState.PENDING;   // CV-A3：INTERRUPTED→PENDING 合法（原经 default=FAILED 同判合法，行为等价）
            case COMPLETED -> false;
        };
        if (!legal) {
            throw new TurnTransitionRejectedException(
                    "illegal turn transition: " + from + " -> " + to);
        }
    }

    /** 断点跳步泛化：跳过计划步骤序列中「已完成的步骤」的交集（保持计划序）。
     *  「已完成步骤集」驱动而非硬编码步骤号——任意步骤拓扑通用。 */
    public static Set<String> stepsToSkip(List<String> plannedSteps, Set<String> completedSteps) {
        Set<String> skip = new LinkedHashSet<>();
        if (plannedSteps == null) {
            return skip;
        }
        Set<String> done = completedSteps == null ? Set.of() : completedSteps;
        for (String step : plannedSteps) {
            if (done.contains(step)) {
                skip.add(step);
            }
        }
        return skip;
    }
}
