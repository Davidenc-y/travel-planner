package com.agentic.framework.llm;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

/**
 * BE-4：LLM 网关装配化总开关（方案附录 A 同构；E-63 防双注册）。
 *
 * <p>不更名不挪包：既有装配（{@code com.travel.aigateway.config.GatewayAutoConfig}，
 * {@code travel.ai.model-registry.enabled} 门控，组件扫描注册）原样保留；本壳仅叠加
 * {@code agentic.framework.llm.enabled} 总开关（缺省 true=现状等价，E-63"扫描仍在"恒真陈述），
 * 为框架对外发布批的真实装配迁移提供主闸门。零 @Bean 零 @Import——对扫描注册的既有
 * @Configuration 做 @Import 即双注册（E-63 禁止）。</p>
 */
@AutoConfiguration
@ConditionalOnProperty(prefix = "agentic.framework.llm", name = "enabled", havingValue = "true", matchIfMissing = true)
public class AiGatewayAutoConfiguration {
    // 修订2：仅装配 com.agentic.framework.* 新包 SPI；平移类保留 @Component 走组件扫描；一切 @Bean 加 @ConditionalOnMissingBean 防双注册
}
