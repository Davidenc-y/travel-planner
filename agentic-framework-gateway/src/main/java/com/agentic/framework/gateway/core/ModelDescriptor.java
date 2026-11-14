package com.agentic.framework.gateway.core;

import java.util.List;

/**
 * M7：模型描述符（注册表单条目的运行时形态，也是 yml 绑定目标）。
 *
 * <p>字段对齐评审 03 §6.1：key（透传 SDK 的模型标识）、provider、displayName、
 * endpointMode（DashScope native/compatible）、baseUrl（OPENAI_COMPATIBLE 必填）、
 * apiKeyEnv（只存环境变量名，D7）、temperature/maxTokens/topP（null=不传）、
 * timeoutSeconds（per-model 超时，null=全局默认）、roles（main/light/embedding/rerank）、
 * selectable（是否对前端可选）、enabled（配额/下线开关）、enableThinking（BX-4a：qwen3.8
 * 系服务端默认开思考——null=不发送参数=旧行为，false=显式关闭）。</p>
 */
public record ModelDescriptor(
        String key,
        ModelProviderType provider,
        String displayName,
        String endpointMode,
        String baseUrl,
        String apiKeyEnv,
        Double temperature,
        Integer maxTokens,
        Double topP,
        Integer timeoutSeconds,
        List<String> roles,
        boolean selectable,
        boolean enabled,
        Boolean enableThinking,
        Boolean multiModel,
        /** CN-H1：嵌入维度上移（默认 1536 由消费面 EmbeddingConfig 兜底；null=未配。
         *  与 Milvus 集合耦合——改值=全量重嵌入+集合重建，勿改语义锚）。 */
        Integer dimensions) {

    public ModelDescriptor {
        roles = roles == null ? List.of() : List.copyOf(roles);
    }

    public ModelDescriptor withEnabled(boolean enabled) {
        return new ModelDescriptor(key, provider, displayName, endpointMode, baseUrl,
                apiKeyEnv, temperature, maxTokens, topP, timeoutSeconds, roles, selectable, enabled,
                enableThinking, multiModel, dimensions);
    }
}
