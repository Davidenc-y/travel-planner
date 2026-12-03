package com.agentic.framework.gateway.provider.openai;

import com.agentic.framework.gateway.core.ChatModelFactory;
import com.agentic.framework.gateway.core.ModelDescriptor;
import com.agentic.framework.gateway.core.ModelProviderType;
import com.agentic.framework.gateway.spi.ChatModelProvider;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;

/**
 * CW-H5a：OpenAI 兼容 ChatModel 供应商实现（含 topP 应用）。
 */
public class OpenAiCompatibleChatModelProvider implements ChatModelProvider {

    @Override
    public String type() {
        return ModelProviderType.OPENAI_COMPATIBLE.name();
    }

    @Override
    public boolean supports(ModelDescriptor descriptor) {
        return descriptor != null && descriptor.provider() == ModelProviderType.OPENAI_COMPATIBLE;
    }

    @Override
    public ChatModel create(ModelDescriptor descriptor, String apiKey) {
        return create(descriptor, apiKey, 60);
    }

    @Override
    public ChatModel create(ModelDescriptor descriptor, String apiKey, int defaultTimeoutSeconds) {
        int timeout = descriptor.timeoutSeconds() != null && descriptor.timeoutSeconds() > 0
                ? descriptor.timeoutSeconds() : Math.max(1, defaultTimeoutSeconds);
        OpenAiApi api = OpenAiApi.builder()
                .baseUrl(ChatModelFactory.normalizeOpenAiBaseUrl(descriptor.baseUrl()))
                .apiKey(apiKey)
                .restClientBuilder(ChatModelFactory.restClientBuilder(timeout))
                .webClientBuilder(ChatModelFactory.webClientBuilder(timeout))
                .build();
        OpenAiChatOptions.Builder options = OpenAiChatOptions.builder().model(descriptor.key());
        if (descriptor.temperature() != null) {
            options.temperature(descriptor.temperature());
        }
        if (descriptor.maxTokens() != null) {
            options.maxTokens(descriptor.maxTokens());
        }
        if (descriptor.topP() != null) {
            options.topP(descriptor.topP());
        }
        return OpenAiChatModel.builder()
                .openAiApi(api)
                .defaultOptions(options.build())
                .build();
    }
}
