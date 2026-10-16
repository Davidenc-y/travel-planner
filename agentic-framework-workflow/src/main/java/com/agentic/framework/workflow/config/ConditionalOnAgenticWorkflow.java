package com.agentic.framework.workflow.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 框架工作流复合条件（BG-4a，装配风格参照 spring-cloud-commons:ConditionalOnDiscoveryEnabled——E-70）。
 *
 * <p>语义：类路径存在 StringRedisTemplate（cancellation 广播通道真实依赖）且
 * {@code agentic.workflow.enabled} 缺省或为 true 时装配。既有 {@code travel.trace.*} 与
 * {@code travel.chat.cancellation.*} 业务 yml 旧键（BT-1 起框架绑定单读 {@code agentic.chat.cancellation.*}，旧键经桥接承接；TraceProperties 已删）
 * 原样保留零触碰（E-71/红线⑧）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Inherited
@ConditionalOnClass(name = "org.springframework.data.redis.core.StringRedisTemplate")
@ConditionalOnProperty(prefix = "agentic.workflow", name = "enabled", havingValue = "true", matchIfMissing = true)
public @interface ConditionalOnAgenticWorkflow {
}
