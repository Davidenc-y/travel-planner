package com.agentic.framework.stream.config;

import com.agentic.framework.stream.service.SseStreamAdapter;
import com.agentic.framework.stream.service.StreamPayloadMapper;
import com.agentic.framework.stream.service.executor.ChatStreamExecutor;
import com.agentic.framework.stream.service.executor.ChatStreamServiceImpl;
import com.agentic.framework.stream.transport.StreamableHttpChannel;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * CM-E9：stream service 四类装配迁移（@Component→@Bean；独立 AutoConfig——
 * FrameworkStreamAutoConfiguration 的 BE-5b"零 service @Bean"审计约束语义不碰）。
 *
 * <p><b>选择性装配语义保持（关键判据）</b>：本类=AutoConfiguration.imports 自动装配承载
 * （原宿主 ChatStreamMarker 扫描锚退役）；语义面=planning 全四类、knowledge 经显式 @Import 仅装配 SseStreamAdapter+StreamPayloadMapper 两适配
 * 且禁 service 子包（chat-domain 依赖 bean 在 knowledge 无上下文=强注即启动失败，BE-5b 硬约束）。
 * 本类以 {@code @ConditionalOnBean(ChatStreamExecutor.class)} 承载同语义：ChatStreamExecutor
 * 实现=chat-domain bean（planning ChatDomainMarker 扫描供给；knowledge 无）→ planning 全四类、
 * knowledge 自动退避（其两适配面由 KnowledgeApplication 显式 @Import 类导入继续承载=类导入
 * 不依赖 @Component）。gateway 扫描仅 GatewayMarker=无 ChatStreamExecutor=退避。
 * bean 面（名/类型/作用域）由 StreamServiceComponentSnapshotTest 快照锁定；@AutoConfigureAfter
 * 按装配依赖序补齐（FrameworkCancellationAutoConfiguration=registry 供给先置）。</p>
 */
@AutoConfiguration
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(prefix = "agentic.stream", name = "enabled", havingValue = "true", matchIfMissing = true) // CV-H2③：可配置关闭（缺省恒开语义保持）
@ConditionalOnBean(ChatStreamExecutor.class) // CX-F8/H1：AgenticStreamProperties ECP 单点化=FrameworkStreamAutoConfiguration
@AutoConfigureAfter(name = {"com.agentic.framework.stream.config.FrameworkCancellationAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.metrics.MetricsAutoConfiguration"})
public class FrameworkStreamServiceAutoConfiguration {

    /** CM-E9：StreamPayloadMapper（组件扫描缺省名=same）。 */
    @Bean
    @ConditionalOnMissingBean
    public StreamPayloadMapper streamPayloadMapper(com.fasterxml.jackson.databind.ObjectMapper objectMapper) {
        return new StreamPayloadMapper(objectMapper);
    }

    /** CM-E9：SseStreamAdapter。 */
    @Bean
    @ConditionalOnMissingBean
    public SseStreamAdapter sseStreamAdapter(StreamPayloadMapper payloadMapper,
            com.agentic.framework.stream.config.AgenticStreamProperties properties) {
        return new SseStreamAdapter(payloadMapper, properties);
    }

    /** CM-E9：ChatStreamServiceImpl（ChatStreamService 接口实现注入面快照锁）。 */
    @Bean
    @ConditionalOnMissingBean
    public ChatStreamServiceImpl chatStreamServiceImpl(ChatStreamExecutor executor,
            com.agentic.framework.stream.config.AgenticStreamProperties props,
            com.agentic.framework.stream.core.StreamMetrics metrics,
            com.agentic.framework.stream.cancellation.registry.TurnCancellationRegistry cancellationRegistry) {
        return new ChatStreamServiceImpl(executor, props, metrics, cancellationRegistry);
    }

    /** CM-E9：StreamableHttpChannel。 */
    @Bean
    @ConditionalOnMissingBean
    public StreamableHttpChannel streamableHttpChannel(
            com.agentic.framework.stream.cancellation.registry.TurnCancellationRegistry registry,
            com.agentic.framework.stream.config.AgenticStreamProperties properties) {
        return new StreamableHttpChannel(registry, properties);
    }

    /** CW-H4 + CW 审计修复：框架缺省 Micrometer 流式指标（需同时存在 MeterRegistry bean，防窄测试上下文装配失败）。 */
    @Bean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnClass(
            name = "io.micrometer.core.instrument.MeterRegistry")
    @org.springframework.boot.autoconfigure.condition.ConditionalOnBean(
            io.micrometer.core.instrument.MeterRegistry.class)
    @ConditionalOnMissingBean(com.agentic.framework.stream.core.StreamMetrics.class)
    public com.agentic.framework.stream.core.StreamMetrics micrometerStreamMetrics(
            io.micrometer.core.instrument.MeterRegistry registry) {
        return new com.agentic.framework.stream.core.MicrometerStreamMetrics(registry);
    }

    /** CX-H1：无 MeterRegistry 的宿主兜底——本类类级 @ConditionalOnBean(ChatStreamExecutor)
     *  已 gated 时（类不装载）由独立 fallback 装配（CX-H1 op1b StreamMetricsFallbackConfiguration）
     *  承担；此处兜底=有 executor 场景的声明序让位面。 */
    @Bean
    @ConditionalOnMissingBean(com.agentic.framework.stream.core.StreamMetrics.class)
    public com.agentic.framework.stream.core.StreamMetrics noopStreamMetricsFallback() {
        return com.agentic.framework.stream.core.NoopStreamMetrics.INSTANCE;
    }
}
