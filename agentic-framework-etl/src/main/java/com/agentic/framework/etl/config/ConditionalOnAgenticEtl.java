package com.agentic.framework.etl.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 框架 ETL 复合条件（BG-4a，装配风格参照 spring-cloud-commons:ConditionalOnDiscoveryEnabled——E-70）。
 *
 * <p>语义：类路径存在 MyBatis-Plus 注解（EtlOutbox outbox 表真实依赖）且
 * {@code agentic.etl.enabled} 缺省或为 true 时装配。既有 {@code travel.etl.change-scan.*}
 * 键（travel.etl.change-scan.* 旧前缀，通道缺省关）经桥接三精确规则承接（BO-2b legacy 类已删）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Inherited
@ConditionalOnClass(name = "com.baomidou.mybatisplus.annotation.TableName")
@ConditionalOnProperty(prefix = "agentic.etl", name = "enabled", havingValue = "true", matchIfMissing = true)
public @interface ConditionalOnAgenticEtl {
}
