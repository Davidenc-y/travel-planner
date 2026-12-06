package com.agentic.framework.stream.config;

import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * CX-H1 op1b：流式指标兜底装配——无 ChatStreamExecutor 宿主（主装配类级 gated 不装载）
 * 仍保证 StreamMetrics bean 可满足（Noop 单例）；有 Micrometer 面（主装配 micrometer bean）
 * 时经 @ConditionalOnMissingBean 让位。@AutoConfigureAfter=主装配优先评估。
 */
@AutoConfiguration
@AutoConfigureAfter(name = {"com.agentic.framework.stream.config.FrameworkStreamServiceAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.metrics.MetricsAutoConfiguration"})
@ConditionalOnClass(com.agentic.framework.stream.core.StreamMetrics.class)
public class FrameworkStreamMetricsFallbackConfiguration {

    @Bean
    @ConditionalOnMissingBean(com.agentic.framework.stream.core.StreamMetrics.class)
    public com.agentic.framework.stream.core.StreamMetrics noopStreamMetrics() {
        return com.agentic.framework.stream.core.NoopStreamMetrics.INSTANCE;
    }
}
