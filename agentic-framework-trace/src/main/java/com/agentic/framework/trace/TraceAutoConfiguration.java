package com.agentic.framework.trace;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * 链路追踪装配化总开关（BI-5 壳，E-73 形态对齐 AiGatewayAutoConfiguration）。
 *
 * <p>既有装配原样保留：追踪执行体（TraceGateway/AgentTraceCollector/Mysql/LogTraceStore/
 * ModelRouteTracker/TtftChannel，@Component）经宿主扫描锚注册（PlanningApplication
 * FrameworkTraceMarker 锚，M16-4 显式化；BE-9b 零成员防静默丢失）；TraceProperties
 * 注册通道双轨（本壳 @EnableConfigurationProperties + FrameworkWorkflowAutoConfiguration
 * 既有条目，键零触碰语义不变）。本壳仅叠加 {@code agentic.trace.enabled} 总开关声明面
 * （缺省 true=现状等价），为 BI-6 TraceStore SPI 收集点提供主闸门。</p>
 */
@AutoConfiguration
@ConditionalOnClass(name = "com.agentic.framework.trace.TraceGateway")
@ConditionalOnProperty(prefix = "agentic.trace", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(AgenticTraceProperties.class)
public class TraceAutoConfiguration {
}
