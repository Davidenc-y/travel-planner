package com.agentic.framework.gateway.provider.dashscope;

import com.agentic.framework.gateway.core.ModelDescriptor;
import com.agentic.framework.gateway.core.ModelProviderType;
import com.agentic.framework.gateway.spi.ChatModelProvider;
import com.alibaba.cloud.ai.dashscope.api.DashScopeApi;
import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatModel;
import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatOptions;
import org.springframework.ai.chat.model.ChatModel;

/**
 * CW-H5a：DashScope Native ChatModel 供应商实现（含 OptionsBackfillChatModel 包装）。
 */
public class DashScopeChatModelProvider implements ChatModelProvider {

    @Override
    public String type() {
        return ModelProviderType.DASHSCOPE_NATIVE.name();
    }

    @Override
    public boolean supports(ModelDescriptor descriptor) {
        return descriptor != null && descriptor.provider() == ModelProviderType.DASHSCOPE_NATIVE;
    }

    @Override
    public ChatModel create(ModelDescriptor d, String apiKey) {
        return create(d, apiKey, 60);
    }

    @Override
    public ChatModel create(ModelDescriptor d, String apiKey, int defaultTimeoutSeconds) {
        int timeout = d.timeoutSeconds() != null && d.timeoutSeconds() > 0
                ? d.timeoutSeconds() : Math.max(1, defaultTimeoutSeconds);
        DashScopeApi api = DashScopeApi.builder()
                .apiKey(apiKey)
                .restClientBuilder(com.agentic.framework.gateway.core.ChatModelFactory.restClientBuilder(timeout))
                .webClientBuilder(com.agentic.framework.gateway.core.ChatModelFactory.webClientBuilder(timeout))
                .build();
        DashScopeChatOptions.DashScopeChatOptionsBuilder options =
                DashScopeChatOptions.builder().model(d.key());
        if (d.temperature() != null) {
            options.temperature(d.temperature());
        }
        if (d.maxTokens() != null) {
            options.maxToken(d.maxTokens());
        }
        if (d.topP() != null) {
            options.topP(d.topP());
        }
        if (d.enableThinking() != null) {
            options.enableThinking(d.enableThinking());
        }
        if (d.multiModel() != null) {
            options.multiModel(d.multiModel());
        }
        DashScopeChatOptions defaults = options.build();
        ChatModel raw = DashScopeChatModel.builder()
                .dashScopeApi(api)
                .defaultOptions(defaults)
                .build();
        if (d.multiModel() != null || d.enableThinking() != null) {
            return new OptionsBackfillChatModel(raw, defaults);
        }
        return raw;
    }
}
