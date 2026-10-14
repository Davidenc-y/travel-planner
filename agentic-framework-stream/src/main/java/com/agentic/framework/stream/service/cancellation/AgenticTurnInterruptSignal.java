package com.agentic.framework.stream.service.cancellation;

/**
 * BR-1（R2 基类形态）：轮次中断信号基类（框架自持，40906 语义载体）——
 * 替代 TurnInterruptedException 对 travel-common ControlFlowException 标记的
 * implements（stream→common 反向边终清的最后一个 main import 前提，E-106）。
 *
 * <p>刻意的隔离设计：本类【不】实现 {@code AgenticCodedException}——若实现，
 * Spring handler 解析会把逃逸中断路由到 AgenticCodedException 专属映射
 * （默认 HTTP 200），而既有契约=经 handleGeneric 收敛（HTTP 500+40906 body，
 * {@code GlobalExceptionHandlerAgenticSignalTest} 钉面）——实现接口即响应漂移
 * （P0 ㊻）。</p>
 *
 * <p>40906 响应收敛双路径不变：HTTP 层=GlobalExceptionHandler 根因分支
 * （log.info+40906，与原 ControlFlowException 分支逐字节等价）；SSE 内部路径=
 * ChatStreamServiceImpl 40906 分派。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public class AgenticTurnInterruptSignal extends RuntimeException {

    /** 轮次中断业务码（handler 映射锚，与原 ControlFlowException 分支字面等值）。 */
    public static final int CODE = 40906;

    public AgenticTurnInterruptSignal(String message) {
        super(message);
    }

    public int getCode() {
        return CODE;
    }
}
