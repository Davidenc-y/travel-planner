package com.agentic.framework.rag;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

/**
 * BE-6b：框架 RAG 装配壳（方案附录 A 同构；E-63 防双注册）。
 *
 * <p>零 @Bean：滞留 knowledge 侧的 strategy/rerank/router/RagDispatcher SPI 实现不在本模块，
 * 无可装配新包 SPI；移动件保留 @Component 走 knowledge 既有组件扫描（E-63"扫描仍在"恒真陈述）。
 * 本壳仅叠加 agentic.framework.rag.enabled 总开关（缺省 true=现状等价），供 BE-7 SPI 提炼与发布批使用。</p>
 */
@AutoConfiguration
@ConditionalOnProperty(prefix = "agentic.framework.rag", name = "enabled", havingValue = "true", matchIfMissing = true)
public class FrameworkRagAutoConfiguration {
    // 修订2：仅装配 com.agentic.framework.* 新包 SPI；平移类保留 @Component 走组件扫描；一切 @Bean 加 @ConditionalOnMissingBean 防双注册
}
