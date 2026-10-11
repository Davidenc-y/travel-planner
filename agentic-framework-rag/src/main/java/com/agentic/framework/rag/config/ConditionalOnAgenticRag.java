package com.agentic.framework.rag.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 框架 RAG 复合条件（BG-3，装配风格参照 spring-cloud-commons:ConditionalOnDiscoveryEnabled——E-70）。
 *
 * <p>语义：类路径存在 RestHighLevelClient（ES 检索与健康探针的真实依赖）且
 * {@code agentic.rag.enabled} 缺省或为 true 时装配。既有 {@code travel.rag.*} 业务键
 * （五旧 Properties 前缀）原样保留零触碰（E-71/红线⑧⑬）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Inherited
@ConditionalOnClass(name = "org.elasticsearch.client.RestHighLevelClient")
@ConditionalOnProperty(prefix = "agentic.rag", name = "enabled", havingValue = "true", matchIfMissing = true)
public @interface ConditionalOnAgenticRag {
}
