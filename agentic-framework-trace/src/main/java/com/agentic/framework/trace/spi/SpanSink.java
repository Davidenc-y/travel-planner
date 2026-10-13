package com.agentic.framework.trace.spi;

/**
 * Span 树收集 SPI（BK-6c/R8：解绑 trace/workflow 对 travel-common trace.SpanCollector
 * 的直接依赖——fw 定义收集契约（不透明句柄 Object），业务侧桥接 bean 委托
 * SpanCollector；缺省 no-op 由 AgentTraceCollector 字段初始化承载）。
 */
public interface SpanSink {

    /** 开始一个 Span（返回不透明句柄，原样传回 endSpan） */
    SpanToken startSpan(String requestId, String kind, String name);

    /** 结束 Span（句柄为 startSpan 返回值；attrs=属性负载） */
    void endSpan(String requestId, SpanToken span, String status, java.util.Map<String, Object> attrs);

    /** 倾泻该请求的 Span 树 JSON（取走即清理；null=无采集） */
    String drainSpansJson(String requestId);
}
