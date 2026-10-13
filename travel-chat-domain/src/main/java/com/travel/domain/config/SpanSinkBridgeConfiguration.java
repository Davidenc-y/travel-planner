package com.travel.domain.config;

import com.agentic.framework.trace.spi.SpanSink;
import com.agentic.framework.trace.spi.SpanToken;
import com.travel.common.trace.SpanCollector;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Map;

/**
 * Span 树收集 SPI 业务桥接（BK-6c2/R8：委托 common SpanCollector 保 t_agent_trace.spans
 * 图流段数据源；SpanCollector bean 缺失态=no-op 降级，形态沿用观测面软化先例）。
 *
 * <p>BP-2：句柄自 Object 收窄为 {@link SpanToken}——{@code SpanCollector.Span} 的
 * 强转移入 {@link CollectorSpanToken} 封装边界（E-104②：强转消除=定界可执行判据）。</p>
 */
@Configuration
public class SpanSinkBridgeConfiguration {

    @Bean
    public SpanSink spanSink(ObjectProvider<SpanCollector> collectorProvider) {
        SpanCollector collector = collectorProvider.getIfAvailable();
        if (collector == null) {
            return new SpanSink() {
                @Override public SpanToken startSpan(String requestId, String kind, String name) { return SpanToken.NOOP; }
                @Override public void endSpan(String requestId, SpanToken span, String status, Map<String, Object> attrs) { }
                @Override public String drainSpansJson(String requestId) { return null; }
            };
        }
        return new SpanSink() {
            @Override
            public SpanToken startSpan(String requestId, String kind, String name) {
                SpanCollector.Span span = collector.startSpan(requestId, kind, name);
                return span == null ? null : new CollectorSpanToken(span);
            }

            @Override
            public void endSpan(String requestId, SpanToken token, String status, Map<String, Object> attrs) {
                if (!(token instanceof CollectorSpanToken(SpanCollector.Span span))) {
                    return;
                }
                collector.endSpan(requestId, span, status, attrs);
            }

            @Override
            public String drainSpansJson(String requestId) {
                return collector.drainSpansJson(requestId);
            }
        };
    }

    /** BP-2：桥内句柄封装——业务 Span 唯一被本 record 持有，裸强转不再外泄 */
    private record CollectorSpanToken(SpanCollector.Span span) implements SpanToken {
    }
}
