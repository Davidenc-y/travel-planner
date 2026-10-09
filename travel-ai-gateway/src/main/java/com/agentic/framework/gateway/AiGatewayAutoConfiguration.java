package com.agentic.framework.gateway;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

/**
 * LLM 网关装配化总开关（BE-4 壳，BF-5 归位 com.agentic.framework.gateway；E-63 防双注册）。
 *
 * <p>既有装配原样保留：{@code com.agentic.framework.gateway.config.GatewayAutoConfig}
 * （{@code travel.ai.model-registry.enabled} 门控+@EnableConfigurationProperties+@Bean 实质化，
 * 经 planning/knowledge @Import 注册——BF-5 勘查修正：BE-4 javadoc「组件扫描注册」实为
 * @Import 注册）；本壳仅叠加 {@code agentic.framework.llm.enabled} 总开关（缺省 true=现状等价，
 * BE 既有 agentic.* 键零触碰），为框架对外发布批的真实装配迁移提供主闸门。
 * 零 @Bean 零 @Import——对既有 @Configuration 做 @Import 即双注册（E-63 禁止，BE-4 辩证裁定遵从）。</p>
 */
@AutoConfiguration
@ConditionalOnProperty(prefix = "agentic.framework.llm", name = "enabled", havingValue = "true", matchIfMissing = true)
public class AiGatewayAutoConfiguration {
    // BF-5：包名中立化完成（com.travel.aigateway→com.agentic.framework.gateway，E-66）；总开关键保持 BE 既有 agentic.framework.llm.enabled
}
