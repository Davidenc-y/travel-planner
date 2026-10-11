package com.agentic.framework.cache.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 框架缓存复合条件（BG-1，装配风格参照 spring-cloud-commons:ConditionalOnDiscoveryEnabled——E-70）。
 *
 * <p>语义：类路径存在 StringRedisTemplate 且 {@code agentic.cache.enabled} 缺省或为 true 时装配。
 * 复合注解统一类级双条件（E-73），消费方单注解即得完整守卫。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Inherited
@ConditionalOnClass(name = "org.springframework.data.redis.core.StringRedisTemplate")
@ConditionalOnProperty(prefix = "agentic.cache", name = "enabled", havingValue = "true", matchIfMissing = true)
public @interface ConditionalOnAgenticCache {
}
