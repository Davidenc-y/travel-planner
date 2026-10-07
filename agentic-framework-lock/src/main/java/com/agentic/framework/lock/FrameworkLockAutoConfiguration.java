package com.agentic.framework.lock;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Import;

/**
 * BE-2：框架锁装配壳（方案附录 A 同构；E-63 防双注册）。
 * 经 @Import 接管改名包 RedissonLockConfig——其自带 @ConditionalOnProperty(travel.lock.redisson.enabled)
 * 原样生效；改名包在一切服务扫描基路径之外，无组件扫描双注册路径。
 */
@AutoConfiguration
@ConditionalOnProperty(prefix = "agentic.framework.lock", name = "enabled", havingValue = "true", matchIfMissing = true)
@Import(RedissonLockConfig.class)
public class FrameworkLockAutoConfiguration {
    // 修订2：仅装配 com.agentic.framework.* 新包 SPI；平移类保留 @Component 走组件扫描；一切 @Bean 加 @ConditionalOnMissingBean 防双注册
}
