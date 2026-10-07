package com.agentic.framework.async;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

/**
 * BE-3：框架异步装配壳（方案附录 A 同构；E-63 防双注册）。
 */
@AutoConfiguration
@ConditionalOnProperty(prefix = "agentic.framework.async", name = "enabled", havingValue = "true", matchIfMissing = true)
public class FrameworkAsyncAutoConfiguration {
    // 修订2：仅装配 com.agentic.framework.* 新包 SPI；平移类保留 @Component 走组件扫描；一切 @Bean 加 @ConditionalOnMissingBean 防双注册
}
