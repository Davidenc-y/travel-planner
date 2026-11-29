package com.agentic.framework.stream.turn.state;

/**
 * BU-8：轮次状态（幂等行状态的中立抽象）。
 *
 * <p>ABSENT=无登记行（幂等键未命中）；PENDING=在途/已登记；COMPLETED=已收口；
 * FAILED=已失败（可复用重跑）；CV-A3：INTERRUPTED=用户中断（可恢复，准入同 FAILED）。
 * 映射面在业务侧（MyBatis 行字符串 ↔ 枚举），框架零业务 schema 依赖。</p>
 */
public enum TurnState {
    ABSENT, PENDING, COMPLETED, FAILED, INTERRUPTED
}
