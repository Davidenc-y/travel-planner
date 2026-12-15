package com.agentic.framework.etl.core;

/**
 * BE-8：通道应用结果（附录 A apply 返回类型；最小实现=成功标记+应用条数+说明）。
 *
 * @param terminalFailure 这次处理最终失败且不应再重投：调用方记失败但 ACK（CY-B5）
 */
public record ChannelResult(boolean success, int applied, String message, boolean terminalFailure) {

    /** CY-B5：三参兼容构造（非终态=既有语义）。 */
    public ChannelResult(boolean success, int applied, String message) {
        this(success, applied, message, false);
    }
}
