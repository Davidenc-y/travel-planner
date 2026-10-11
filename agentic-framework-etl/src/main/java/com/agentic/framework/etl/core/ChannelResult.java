package com.agentic.framework.etl.core;

/**
 * BE-8：通道应用结果（附录 A apply 返回类型；最小实现=成功标记+应用条数+说明）。
 */
public record ChannelResult(boolean success, int applied, String message) {
}
