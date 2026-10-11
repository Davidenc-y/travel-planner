package com.agentic.framework.trace.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 链路追踪配置属性（BI-5，前缀 {@code agentic.trace.*}——E-71 全覆盖铁律：新模块入
 * agentic-framework-* 守卫域，声明面必须在此）。
 *
 * <p>过渡期披露：现行运行时配置键仍为 {@code travel.trace.*}（TraceProperties，键零触碰
 * 红线；MysqlTraceStore/LogTraceStore @ConditionalOnProperty 消费）；本类 {@code enabled}
 * 为新部署声明面，消费接线随 BI-6 TraceStore SPI 收集点统一（BG 批 ttlJitterPercent /
 * BI-1 AgenticGatewayProperties 同形态判例）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Validated
@ConfigurationProperties(prefix = "agentic.trace")
public class AgenticTraceProperties {

    /** 框架链路追踪总开关声明面（缺省 true=现状开；BI-6 SPI 收集点接线消费）。 */
    private boolean enabled = true;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }
}
