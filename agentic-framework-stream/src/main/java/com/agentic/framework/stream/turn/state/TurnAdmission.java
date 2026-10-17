package com.agentic.framework.stream.turn.state;

/**
 * BU-8（R4 错误码翻译边界）：轮次准入结果枚举——状态机的唯一产出形态。
 * 业务层将其映射为业务码/放行动作（40904/重放/复用等）——框架零业务 ErrorCode。
 *
 * <ul>
 *   <li>FRESH：全新执行（无登记/占位行收编）；</li>
 *   <li>DUPLICATE_IN_FLIGHT：同键在途（业务→40904 退避重试）；</li>
 *   <li>RESUMED_FULL：FAILED 复用全量重跑（复用原用户消息）；</li>
 *   <li>RESUMED_WITH_BREAKPOINT：已收口快照重放（断点快照语义）。</li>
 * </ul>
 */
public enum TurnAdmission {
    FRESH, DUPLICATE_IN_FLIGHT, RESUMED_FULL, RESUMED_WITH_BREAKPOINT
}
