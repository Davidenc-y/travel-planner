package com.agentic.framework.gateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * LLM 网关配置属性（BI-1，前缀 {@code agentic.gateway.*}——E-71 全覆盖铁律：改名后本模块
 * 纳入 agentic-framework-* 守卫域，声明面必须在此）。
 *
 * <p>过渡期披露：现行运行时总开关仍为 {@code agentic.framework.llm.enabled}
 * （AiGatewayAutoConfiguration @ConditionalOnProperty 消费，键零触碰）；本类 {@code enabled}
 * 为新部署声明面，消费接线随 BI-2 路由 Strategy 注册体统一，同一决策点不混用两种机制
 * （BG 批 ttlJitterPercent 同形态）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Validated
@ConfigurationProperties(prefix = "agentic.gateway")
public class AgenticGatewayProperties {

    /** 框架 LLM 网关总开关声明面（缺省 true=现状开；BI-2 路由注册体接线消费）。 */
    private boolean enabled = true;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }
}
