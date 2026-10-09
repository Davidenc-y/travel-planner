package com.agentic.framework.cache;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

/**
 * 框架缓存装配（BE-1 壳；装配风格参照 spring-boot-autoconfigure:RedisAutoConfiguration——E-70）。
 *
 * <p>容器面盘点（BF-1）：RedisKeyRegistry/TtlJitter 为纯静态工具，RedisResultCache 为按前缀
 * {@code new} 构造的库类（消费方各自持有 travel:attr:/travel:cache: 等实例）——本模块现无容器
 * bean 可注册，@Bean 实质化随 BF-9 的 @EnableConfigurationProperties(Properties) 通道补齐；
 * 强注册单例反而改变每前缀多实例语义（功能不变红线）。</p>
 */
@AutoConfiguration
@ConditionalOnClass(name = "org.springframework.data.redis.core.StringRedisTemplate")
@ConditionalOnProperty(prefix = "agentic.framework.cache", name = "enabled", havingValue = "true", matchIfMissing = true)
public class FrameworkCacheAutoConfiguration {
    // BF-1：包名中立化完成（com.agentic.framework.cache）；@Bean 实质化留 BF-9 Properties 通道（容器面盘点见类 Javadoc）
}
