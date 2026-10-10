package com.agentic.framework.stream.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 框架流式复合条件（BG-2，装配风格参照 spring-cloud-commons:ConditionalOnDiscoveryEnabled——E-70）。
 *
 * <p>语义：类路径存在 SseEmitter（SseStreamAdapter 传输层真实依赖，spring-webmvc）且
 * {@code agentic.stream.enabled} 缺省或为 true 时装配。既有 {@code travel.chat.stream.*}
 * 业务键（ChatStreamProperties 旧前缀）原样保留零触碰（E-71/红线⑧）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Inherited
@ConditionalOnClass(name = "org.springframework.web.servlet.mvc.method.annotation.SseEmitter")
@ConditionalOnProperty(prefix = "agentic.stream", name = "enabled", havingValue = "true", matchIfMissing = true)
public @interface ConditionalOnAgenticStream {
}
