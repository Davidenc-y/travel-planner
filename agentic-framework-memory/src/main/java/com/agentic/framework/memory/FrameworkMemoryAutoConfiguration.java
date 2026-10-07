package com.agentic.framework.memory;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

/**
 * BE-10b：框架记忆装配壳（方案附录 A 同构；E-63 防双注册）。
 *
 * <p>零 @Bean：travel-memory 移动件保 com.travel.memory 包名——MemoryModuleMarker 扫描锚原样覆盖；
 * chat-domain 改名件经 FrameworkMemoryMarker 新锚挂 PlanningApplication（E-63"扫描仍在"恒真陈述）。
 * 壳仅叠加 agentic.framework.memory.enabled 总开关（缺省 true=现状等价）。</p>
 */
@AutoConfiguration
@ConditionalOnProperty(prefix = "agentic.framework.memory", name = "enabled", havingValue = "true", matchIfMissing = true)
public class FrameworkMemoryAutoConfiguration {
    // 修订2：仅装配 com.agentic.framework.* 新包 SPI；平移类保留 @Component 走组件扫描；一切 @Bean 加 @ConditionalOnMissingBean 防双注册
}
