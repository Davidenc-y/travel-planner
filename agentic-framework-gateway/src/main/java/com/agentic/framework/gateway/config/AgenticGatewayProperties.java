package com.agentic.framework.gateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * LLM 网关配置属性（BI-1，前缀 {@code agentic.gateway.*}——E-71 全覆盖铁律：改名后本模块
 * 纳入 agentic-framework-* 守卫域，声明面必须在此）。
 *
 * <p>CE-E2 键归位：运行时总开关=本类 {@code enabled}（{@code agentic.gateway.enabled}，
 * AiGatewayAutoConfiguration @ConditionalOnProperty 同键单源消费；R3-2 实读旧键
 * {@code agentic.framework.llm.enabled} 全域零存在=直改安全，缺省开行为不变）。</p>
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
