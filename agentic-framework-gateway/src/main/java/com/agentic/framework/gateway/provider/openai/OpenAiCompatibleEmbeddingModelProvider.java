package com.agentic.framework.gateway.provider.openai;

import com.agentic.framework.gateway.core.ChatModelFactory;
import com.agentic.framework.gateway.core.ModelDescriptor;
import com.agentic.framework.gateway.core.ModelProviderType;
import com.agentic.framework.gateway.spi.EmbeddingModelProvider;
import org.springframework.ai.document.MetadataMode;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.ai.openai.api.OpenAiApi;

/**
 * CW-H5a：OpenAI 兼容 EmbeddingModel 供应商实现。
 */
public class OpenAiCompatibleEmbeddingModelProvider implements EmbeddingModelProvider {

    @Override
    public String type() {
        return ModelProviderType.OPENAI_COMPATIBLE.name();
    }

    @Override
    public boolean supports(ModelDescriptor descriptor) {
        return descriptor != null && descriptor.provider() == ModelProviderType.OPENAI_COMPATIBLE;
    }

    @Override
    public EmbeddingModel create(ModelDescriptor descriptor, String apiKey) {
        Integer dims = descriptor.dimensions() == null ? 1536 : descriptor.dimensions();
        OpenAiApi api = OpenAiApi.builder()
                .baseUrl(ChatModelFactory.normalizeOpenAiBaseUrl(descriptor.baseUrl()))
                .apiKey(apiKey)
                .build();
        OpenAiEmbeddingOptions opts = OpenAiEmbeddingOptions.builder()
                .model(descriptor.key())
                .dimensions(dims)
                .build();
        return new OpenAiEmbeddingModel(api, MetadataMode.EMBED, opts);
    }
}
