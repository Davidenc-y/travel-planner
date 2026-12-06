package com.travel.domain.agent.support;

/** CX-B3（F-7）：中断因由判定单源——遍历 cause 链（≤16 层），命中任一中断形态即 true。
 *  调用方据此把"用户主动停止"从 log.error 降噪为 log.info（正常业务路径非系统错误）。 */
public final class InterruptCauseSupport {

    private InterruptCauseSupport() {
    }

    /** true=中断因由（InterruptedException / Redis 命令中断 / 回合中断异常 / 取消信号 / 取消异常）。 */
    public static boolean isInterrupt(Throwable e) {
        Throwable cur = e;
        int depth = 0;
        while (cur != null && depth < 16) {
            if (cur instanceof InterruptedException
                    || cur instanceof io.lettuce.core.RedisCommandInterruptedException
                    || cur instanceof com.agentic.framework.stream.cancellation.TurnInterruptedException
                    || cur instanceof com.agentic.framework.stream.cancellation.AgenticTurnInterruptSignal
                    || cur instanceof java.util.concurrent.CancellationException) {
                return true;
            }
            cur = cur.getCause();
            depth++;
        }
        return false;
    }
}
