package com.agentic.framework.gateway.core;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * M7：模型注册表配置绑定（{@code agentic.ai.model-registry.*}；BT-1 前缀就地迁移——业务 yml 旧键
 * travel.ai.model-registry.* 经 NamespaceBridge 通用投影 {ns}.*→agentic.* 等价承接，yml 与消费方零跟改）。
 *
 * <p>enabled=false（或缺失）时 GatewayAutoConfig 不装配，退回旧 AiModelConfig 行为
 * （回滚开关，Batch 2 接入后生效）；models 为注册表唯一事实源。</p>
 *
 * @deprecated E-103 三段式②终态：业务消费方零注入（唯一消费点=ModelGatewayAssembly 内
 * ModelRegistry/ChatModelFactory @Bean 构造参数），注册点已单化（BO-1：外层
 * AiGatewayAutoConfiguration 注册移除，本类仅由嵌套装配注册）。删除时点=BO-2b 统一删除轮
 * （零注入+零注册双核验后）；BT-1 前缀迁移后绑定单读 {@code agentic.ai.model-registry}，键值等价零变更。
 */
@Deprecated
@ConfigurationProperties(prefix = "agentic.ai.model-registry")
public record ModelProperties(
        boolean enabled,
        int defaultTimeoutSeconds,
        List<ModelDescriptor> models) {

    public ModelProperties {
        models = models == null ? List.of() : List.copyOf(models);
        if (defaultTimeoutSeconds <= 0) {
            defaultTimeoutSeconds = 120;
        }
    }
}
