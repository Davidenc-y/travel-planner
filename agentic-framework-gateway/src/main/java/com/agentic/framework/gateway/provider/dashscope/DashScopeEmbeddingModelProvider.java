package com.agentic.framework.gateway.provider.dashscope;

import com.agentic.framework.gateway.core.ModelDescriptor;
import com.agentic.framework.gateway.core.ModelProviderType;
import com.agentic.framework.gateway.spi.EmbeddingModelProvider;
import com.alibaba.cloud.ai.dashscope.api.DashScopeApi;
import com.alibaba.cloud.ai.dashscope.embedding.DashScopeEmbeddingModel;
import com.alibaba.cloud.ai.dashscope.embedding.DashScopeEmbeddingOptions;
import org.springframework.ai.document.MetadataMode;
import org.springframework.ai.embedding.EmbeddingModel;

/**
 * CW-H5a：DashScope Native EmbeddingModel 供应商实现。
 */
public class DashScopeEmbeddingModelProvider implements EmbeddingModelProvider {

    @Override
    public String type() {
        return ModelProviderType.DASHSCOPE_NATIVE.name();
    }

    @Override
    public boolean supports(ModelDescriptor descriptor) {
        return descriptor != null && descriptor.provider() == ModelProviderType.DASHSCOPE_NATIVE;
    }

    @Override
    public EmbeddingModel create(ModelDescriptor descriptor, String apiKey) {
        Integer dims = descriptor.dimensions() == null ? 1536 : descriptor.dimensions();
        DashScopeApi api = DashScopeApi.builder().apiKey(apiKey).build();
        DashScopeEmbeddingOptions opts = DashScopeEmbeddingOptions.builder()
                .model(descriptor.key())
                .dimensions(dims)
                .build();
        return new DashScopeEmbeddingModel(api, MetadataMode.EMBED, opts);
    }
}
