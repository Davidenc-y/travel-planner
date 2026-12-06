package com.agentic.framework.gateway.refresh;

import com.agentic.framework.gateway.core.ModelRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

/**
 * CT-D4：模型热更监听 auto-config 装配（chat-domain @Component 形态的框架化承接）。
 *
 * <p>双条件守卫：①ConditionalOnClass 字符串形=spring-cloud 缺席宿主（stream-gateway）
 * 零加载零类初始化风险；②ConditionalOnProperty(agentic.ai.model-registry.enabled,
 * havingValue=true)=注册表关闸时监听不装配（与模型注册表本体开关同源同语义）。
 * @ConditionalOnMissingBean=宿主显式自定义监听时让位（防双监听双 rebuild 第二道闸）。</p>
 */
@AutoConfiguration
@ConditionalOnClass(name = "org.springframework.cloud.context.environment.EnvironmentChangeEvent")
@ConditionalOnProperty(name = "agentic.ai.model-registry.enabled", havingValue = "true")
// CX-H1 op3：gateway 总闸同源（matchIfMissing=true=缺省态装配）+装配排序（registry bean 先建）
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(prefix = "agentic.gateway",
        name = "enabled", havingValue = "true", matchIfMissing = true)
@org.springframework.boot.autoconfigure.AutoConfigureAfter(
        com.agentic.framework.gateway.config.AiGatewayAutoConfiguration.class)
public class RefreshListenerAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public ModelRegistryRefreshListener modelRegistryRefreshListener(
            ModelRegistry registry, Environment environment,
            // CV-H8c③④：工厂/活 properties/熔断守卫三 provider（缺位=对应热更面 no-op）
            ObjectProvider<com.agentic.framework.gateway.core.ChatModelFactory> factory,
            ObjectProvider<com.agentic.framework.gateway.config.AgenticGatewayModelProperties> liveProps,
            ObjectProvider<com.agentic.framework.gateway.guard.ModelCircuitGuard> circuitGuard,
            ObjectProvider<com.agentic.framework.gateway.core.EmbeddingModelFactory> embeddingFactory) {
        return new ModelRegistryRefreshListener(registry, environment, factory, liveProps, circuitGuard, embeddingFactory);
    }
}
