package com.travel.knowledge.config;

import com.alibaba.cloud.ai.dashscope.api.DashScopeApi;
import com.alibaba.cloud.ai.dashscope.embedding.DashScopeEmbeddingModel;
import com.alibaba.cloud.ai.dashscope.embedding.DashScopeEmbeddingOptions;
import com.agentic.framework.gateway.core.ChatModelFactory;
import com.agentic.framework.gateway.core.ModelProviderType;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import com.agentic.framework.gateway.core.GatewayException;
import com.agentic.framework.gateway.core.ModelDescriptor;
import com.agentic.framework.gateway.core.ModelRegistry;
import org.springframework.ai.document.MetadataMode;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Value;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * Embedding 模型配置
 *
 * <p>使用 DashScope text-embedding-v2，用于景点向量化写入 Milvus。
 * M7 Batch 4：模型名与 api-key 改从模型注册表读取（embedding 描述符，
 * roles=[embedding]、selectable=false），行为不变——SDK 默认模型即
 * text-embedding-v2，注册表强制校验 key 一致；api-key 走 D7 环境变量语义。</p>
 *
 * <p>MM-7：模型键配置化——原硬编码常量改读 {@code travel.ai.embedding.model}
 * （yml 可再经 {@code AI_EMBEDDING_MODEL} 环境变量覆盖），默认值与原常量逐字节
 * 一致，默认零配置行为不变；注册表校验逻辑（存在/enabled/键一致）原样保留。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@Configuration
public class EmbeddingConfig {

    /** MM-7/BX-4c：模型键配置化——E-148（CH-A4）：码内陈旧默认 qwen3.7-text-embedding 已删；
     *  CY-D4 op b3（L-7）：committed yml 面已环境化为 {@code ${AI_EMBEDDING_MODEL:qwen3.7-text-embedding}}
     *  （本 javadoc 与之对齐；缺键/空值由 modelRegistry.get().orElseThrow 在 bean 创建期 fail-fast）。 */
    @Value("${travel.ai.embedding.model:}")
    private String embeddingModelKey;

    private final ModelRegistry modelRegistry;
    private final Environment environment;
    private final com.agentic.framework.gateway.core.EmbeddingModelFactory embeddingModelFactory;
    /** CV-H8b②：缺键放行键（false=注册表缺键 fail-fast boot 失败；true=WARN+Noop 旧面）。 */
    private final boolean lenient;

    public EmbeddingConfig(ModelRegistry modelRegistry, Environment environment,
                           com.agentic.framework.gateway.core.EmbeddingModelFactory embeddingModelFactory,
                           @Value("${travel.embedding.lenient:false}") boolean lenient) {
        this.modelRegistry = modelRegistry;
        this.environment = environment;
        this.embeddingModelFactory = embeddingModelFactory;
        this.lenient = lenient;
    }

    @Bean
    public EmbeddingModel embeddingModel() {
        // CL-C7：冷克隆守卫（v1.2 第二断点）——none 哨兵键或注册表缺键=WARN+Noop 降级装配
        //（boot 可起；embed 调用面报降级语义=检索面显式失败而非启动失败）。
        if ("none".equals(embeddingModelKey)) {
            log.warn("[EmbeddingConfig] embedding 模型键={} 未注册（none 哨兵/冷克隆态）——降级 Noop 装配"
                    + "（检索 embedding 调用将显式失败，ES-only 检索不受累）", embeddingModelKey);
            return new NoopEmbeddingModel();
        }
        if (modelRegistry.get(embeddingModelKey).isEmpty()) {
            if (!lenient) {
                // CV-H8b②：非 none 缺键 fail-fast（回退键 travel.embedding.lenient=true）
                throw new GatewayException("Embedding 模型键未注册（缺键 fail-fast；回退键 travel.embedding.lenient=true）: "
                        + embeddingModelKey);
            }
            log.warn("[EmbeddingConfig] embedding 模型键={} 未注册（lenient 放行）——降级 Noop 装配"
                    + "（检索 embedding 调用将显式失败，ES-only 检索不受累）", embeddingModelKey);
            return new NoopEmbeddingModel();
        }
        ModelDescriptor descriptor = modelRegistry.get(embeddingModelKey)
                .orElseThrow(() -> new GatewayException(
                        "Embedding 模型未注册: " + embeddingModelKey));
        if (!descriptor.enabled()) {
            throw new GatewayException("Embedding 模型未启用: " + embeddingModelKey);
        }
        if (!embeddingModelKey.equals(descriptor.key())) {
            throw new GatewayException("Embedding 模型键不一致: " + descriptor.key());
        }
        // CT-H3：客户端构建全委托网关工厂（provider 分叉/baseUrl 规范化/dimensions 缺省 1536/
        // key 解析链=工厂单源；模型名=descriptor.key()〔键一致性校验已在本方法上方业务语义面〕）。
        // 工厂 null-safe fail-closed（disabled/key 空解析=null）→ 业务侧保持 GatewayException
        // fail-fast（消息锚="API Key 缺失"=既有测试契约）。
        EmbeddingModel created = embeddingModelFactory.obtain(descriptor, environment);
        if (created == null) {
            throw new GatewayException("Embedding API Key 缺失: " + descriptor.apiKeyEnv());
        }
        return created;
    }

    /** CL-C7：冷克隆降级形态（none 哨兵/注册表缺键）——boot 可起；embed/call 调用显式降级失败语义。
     *  javap oracle：接口抽象面=call(EmbeddingRequest)+embed(Document)，其余 default。 */
    static final class NoopEmbeddingModel implements EmbeddingModel {
        @Override
        public org.springframework.ai.embedding.EmbeddingResponse call(
                org.springframework.ai.embedding.EmbeddingRequest request) {
            throw new GatewayException("Embedding 降级态（none 哨兵未配模型），向量生成不可用");
        }

        @Override
        public float[] embed(org.springframework.ai.document.Document document) {
            throw new GatewayException("Embedding 降级态（none 哨兵未配模型），向量生成不可用");
        }
    }
}
