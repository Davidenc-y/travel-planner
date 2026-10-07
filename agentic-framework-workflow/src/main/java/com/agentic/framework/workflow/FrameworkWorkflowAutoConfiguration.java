package com.agentic.framework.workflow;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

/**
 * BE-9b：框架工作流装配壳（方案附录 A 同构；E-63 防双注册）。
 *
 * <p>零 @Bean：移动件经 PlanningApplication 增挂三扫描锚（FrameworkWorkflowMarker/
 * FrameworkCancellationMarker/FrameworkTraceMarker）沿用组件扫描（E-63"扫描仍在"恒真陈述），
 * 壳仅叠加 agentic.framework.workflow.enabled 总开关（缺省 true=现状等价）。</p>
 */
@AutoConfiguration
@ConditionalOnProperty(prefix = "agentic.framework.workflow", name = "enabled", havingValue = "true", matchIfMissing = true)
public class FrameworkWorkflowAutoConfiguration {
    // 修订2：仅装配 com.agentic.framework.* 新包 SPI；平移类保留 @Component 走组件扫描；一切 @Bean 加 @ConditionalOnMissingBean 防双注册
}
