package com.agentic.framework.stream.turn.state;

/**
 * BU-8：非法状态转移拒绝（状态表守卫违例时抛出——如 COMPLETED → 任何态）。
 * 框架中性异常（无业务码）；业务层决定是否转译为业务响应。
 */
public class TurnTransitionRejectedException extends RuntimeException {

    public TurnTransitionRejectedException(String message) {
        super(message);
    }
}
