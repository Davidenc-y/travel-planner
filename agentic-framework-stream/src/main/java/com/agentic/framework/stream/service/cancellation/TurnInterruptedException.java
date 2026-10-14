package com.agentic.framework.stream.service.cancellation;

/**
 * M6-36：轮次被用户中断（执行已中断）。
 *
 * <p>由 ChatService.runStream 在路由前/落库前检查中断标记时抛出；外层按既有
 * 异常路径 failTurn（幂等保持 FAILED），不落库 assistant 回答。</p>
 *
 * <p>BR-1（R2 基类形态）：改 extends 框架自持 {@link AgenticTurnInterruptSignal}
 * （40906 载体）并删 ControlFlowException implements——stream→common 反向边终清
 * （E-106）；AA-1a 的 40906 log.info 收敛链路不变：GlobalExceptionHandler 根因分支
 * 改钉本类父级（HTTP 响应逐字节等价），SSE 内部路径=ChatStreamServiceImpl 40906
 * 分派不变。</p>
 */
public class TurnInterruptedException extends AgenticTurnInterruptSignal {

    public TurnInterruptedException(String message) {
        super(message);
    }
}
