package com.agentic.framework.memory.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 框架记忆复合条件（BG-4b，装配风格参照 spring-cloud-commons:ConditionalOnDiscoveryEnabled——E-70）。
 *
 * <p>语义：类路径存在 StringRedisTemplate（RedisSummaryStoreAdapter bean 真实依赖）且
 * {@code agentic.memory.enabled} 缺省或为 true 时装配。既有 {@code travel.memory.shortterm.*}/
 * {@code travel.chat.title.*}/{@code travel.chat.session.*}/{@code travel.chat.idempotency.*}/
 * {@code travel.llm.*} 键原样保留零触碰（E-71/红线⑧；@Value 直读点留 BG-5 兼容层统一）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Inherited
@ConditionalOnClass(name = "org.springframework.data.redis.core.StringRedisTemplate")
@ConditionalOnProperty(prefix = "agentic.memory", name = "enabled", havingValue = "true", matchIfMissing = true)
public @interface ConditionalOnAgenticMemory {
}
