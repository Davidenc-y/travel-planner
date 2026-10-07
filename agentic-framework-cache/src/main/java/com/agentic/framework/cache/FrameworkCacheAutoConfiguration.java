package com.agentic.framework.cache;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

/**
 * BE-1：框架缓存装配壳（方案附录 A 逐字誊写基线）。
 */
@AutoConfiguration
@ConditionalOnClass(name = "org.springframework.data.redis.core.StringRedisTemplate")
@ConditionalOnProperty(prefix = "agentic.framework.cache", name = "enabled", havingValue = "true", matchIfMissing = true)
public class FrameworkCacheAutoConfiguration {
    // 修订2：仅装配 com.agentic.framework.* 新包 SPI；平移类保留 @Component 走组件扫描；一切 @Bean 加 @ConditionalOnMissingBean 防双注册
}
