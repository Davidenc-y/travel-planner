package com.agentic.framework.gateway.core;

import com.alibaba.cloud.ai.dashscope.api.DashScopeApi;
import com.alibaba.cloud.ai.dashscope.embedding.DashScopeEmbeddingModel;
import com.alibaba.cloud.ai.dashscope.embedding.DashScopeEmbeddingOptions;
import org.springframework.ai.document.MetadataMode;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.core.env.Environment;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * CT-H3：Embedding 模型网关工厂（ChatModelFactory 同包同风格——缓存键=ModelDescriptor
 * record 值等价；provider 分叉 DASHSCOPE_NATIVE/OPENAI_COMPATIBLE；baseUrl 规范化复用
 * {@link ChatModelFactory#normalizeOpenAiBaseUrl} 单源；dimensions 缺省 1536=与 Milvus
 * 集合一致【BX-4c 口径】）。
 *
 * <p>null-safe fail-closed 契约：descriptor==null / !enabled / apiKeyEnv 解析空 → 返回
 * null（缺省策略由调用方决定——业务侧保持 GatewayException fail-fast 语义）。
 * 逻辑自业务 EmbeddingConfig 客户端构建段平移（行为等价上收；key 链路=ModelRegistry
 * 描述符单源）。@ConditionalOnMissingBean 语义由调用方注入形态承载（业务可自定义覆盖）。</p>
 */
public class EmbeddingModelFactory {

    /** 缓存键=ModelDescriptor（record 值等价——描述符不变=同实例复用〔行为等价红线〕）。 */
    private final ConcurrentMap<ModelDescriptor, EmbeddingModel> cache = new ConcurrentHashMap<>();

    /** 构建入口（null-safe；缓存复用）。 */
    public EmbeddingModel obtain(ModelDescriptor descriptor, Environment environment) {
        if (descriptor == null || !descriptor.enabled()) {
            return null;
        }
        return cache.computeIfAbsent(descriptor, d -> build(d, environment));
    }

    private EmbeddingModel build(ModelDescriptor descriptor, Environment environment) {
        String apiKey = resolveKey(descriptor, environment);
        if (apiKey == null) {
            return null; // fail-closed：key 解析空=不构建（computeIfAbsent null=不落映射，obtain 返 null）
        }
        Integer dims = descriptor.dimensions() == null ? 1536 : descriptor.dimensions();
        if (descriptor.provider() == ModelProviderType.OPENAI_COMPATIBLE) {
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
        DashScopeApi api = DashScopeApi.builder().apiKey(apiKey).build();
        DashScopeEmbeddingOptions opts = DashScopeEmbeddingOptions.builder()
                .model(descriptor.key())
                .dimensions(dims)
                .build();
        return new DashScopeEmbeddingModel(api, MetadataMode.EMBED, opts);
    }

    /** key 解析（env property 优先→系统环境；双双缺失=null=fail-closed 由调用方定策略）。 */
    private String resolveKey(ModelDescriptor descriptor, Environment environment) {
        String value = environment.getProperty(descriptor.apiKeyEnv());
        if (value == null || value.isBlank()) {
            value = System.getenv(descriptor.apiKeyEnv());
        }
        if (value == null || value.isBlank()) {
            return null;
        }
        return value;
    }
}
