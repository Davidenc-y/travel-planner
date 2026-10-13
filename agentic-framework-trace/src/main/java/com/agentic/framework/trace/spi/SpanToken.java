package com.agentic.framework.trace.spi;

/**
 * BP-2：Span 句柄定界——{@link SpanSink#startSpan} 返回、{@link SpanSink#endSpan}
 * 原样回传的不透明句柄，自 Object 收窄（E-104②：框架公开 API 禁裸 Object 业务载荷）。
 *
 * <p>形态裁决：不透明句柄无消费方类型分派（start→end 原样透传，业务桥内封装唯一
 * 强转边界），接口+常量即足；不取 sealed（BP-1 判例：unnamed module 同包约束，
 * 业务桥子类跨包不可 permits）。no-op 缺省由 {@link #NOOP} 单例承载（原
 * AgentTraceCollector 匿名 {@code new Object()} 每次分配消除）。</p>
 */
public interface SpanToken {

    /** no-op 句柄常量（无采集侧缺省句柄） */
    SpanToken NOOP = new SpanToken() {
    };
}
