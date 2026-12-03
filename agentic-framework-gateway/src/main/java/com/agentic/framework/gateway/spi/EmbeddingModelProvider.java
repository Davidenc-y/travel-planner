package com.agentic.framework.gateway.spi;

import com.agentic.framework.gateway.core.ModelDescriptor;
import org.springframework.ai.embedding.EmbeddingModel;

/**
 * CW-H5a：EmbeddingModel 供应商端口——新增厂商=新增实现 + ServiceLoader 记录。
 */
public interface EmbeddingModelProvider {

    /** 支持的 provider 类型（与 ModelDescriptor.provider 对应）。 */
    String type();

    boolean supports(ModelDescriptor descriptor);

    EmbeddingModel create(ModelDescriptor descriptor, String apiKey);
}
