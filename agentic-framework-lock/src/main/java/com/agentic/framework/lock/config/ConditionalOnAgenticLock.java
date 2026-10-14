package com.agentic.framework.lock.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 框架锁复合条件（BG-2，装配风格参照 spring-cloud-commons:ConditionalOnDiscoveryEnabled——E-70）。
 *
 * <p>语义：类路径存在 StringRedisTemplate（RedisSetnxLockPort 真实依赖）且
 * {@code agentic.lock.enabled} 缺省或为 true 时装配。既有 travel.lock.* 旧键业务开关
 * （redisson/setnx 通道）经 NamespaceBridge 桥接投影续命、零触碰（E-71/红线⑧），本注解只承载框架层总开关。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Inherited
@ConditionalOnClass(name = "org.springframework.data.redis.core.StringRedisTemplate")
@ConditionalOnProperty(prefix = "agentic.lock", name = "enabled", havingValue = "true", matchIfMissing = true)
public @interface ConditionalOnAgenticLock {
}
