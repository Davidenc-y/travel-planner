package com.travel.domain.config;

import com.agentic.framework.trace.spi.SpanSink;
import com.travel.common.trace.SpanCollector;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Map;

/**
 * Span 树收集 SPI 业务桥接（BK-6c2/R8：委托 common SpanCollector 保 t_agent_trace.spans
 * 图流段数据源；SpanCollector bean 缺失态=no-op 降级，形态沿用观测面软化先例）。
 */
@Configuration
public class SpanSinkBridgeConfiguration {

    @Bean
    public SpanSink spanSink(ObjectProvider<SpanCollector> collectorProvider) {
        SpanCollector collector = collectorProvider.getIfAvailable();
        if (collector == null) {
            return new SpanSink() {
                @Override public Object startSpan(String requestId, String kind, String name) { return new Object(); }
                @Override public void endSpan(String requestId, Object span, String status, Map<String, Object> attrs) { }
                @Override public String drainSpansJson(String requestId) { return null; }
            };
        }
        return new SpanSink() {
            @Override
            public Object startSpan(String requestId, String kind, String name) {
                return collector.startSpan(requestId, kind, name);
            }

            @Override
            public void endSpan(String requestId, Object span, String status, Map<String, Object> attrs) {
                collector.endSpan(requestId, (SpanCollector.Span) span, status, attrs);
            }

            @Override
            public String drainSpansJson(String requestId) {
                return collector.drainSpansJson(requestId);
            }
        };
    }
}
