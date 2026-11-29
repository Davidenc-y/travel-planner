package com.agentic.framework.gateway.core;

import com.alibaba.cloud.ai.dashscope.api.DashScopeApi;
import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatModel;
import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatOptions;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import com.agentic.framework.gateway.config.AgenticGatewayModelProperties;
import org.springframework.core.env.Environment;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.client.reactive.JdkClientHttpConnector;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * M7：ChatModel 工厂——按描述符构建并缓存（computeIfAbsent 单飞），吸收 Provider 差异。
 *
 * <p>超时注入沿用 AiModelConfig F24 修复模式（RestClient/WebClient 双通道）；
 * per-model timeoutSeconds 优先，否则全局 defaultTimeoutSeconds。
 * key 一律从 apiKeyEnv 指向的环境变量解析（D7），缺失抛 GatewayException。</p>
 */
@Slf4j
public class ChatModelFactory {

    private final AgenticGatewayModelProperties.Registry properties;
    private final Environment environment;
    /** CO-H1b：缓存键=ModelDescriptor（record 值等价——描述符不变=同实例复用〔行为等价红线〕，
     *  任一字段变=新实例构建〔热更最后一公里：同 key 换描述符陈旧实例命中根除〕）；
     *  实例数=配置版本数天然有界。 */
    private final ConcurrentMap<ModelDescriptor, ChatModel> cache = new ConcurrentHashMap<>();

    public ChatModelFactory(AgenticGatewayModelProperties.Registry properties, Environment environment) {
        this.properties = properties;
        this.environment = environment;
    }

    /**
     * CV-H8c③：注册表重建后清理陈旧实例（cache 只增不减的退役通道——
     * 不在 current 值集合的描述符项移除；AutoCloseable 实例 close（失败 WARN 不阻断）。
     */
    public void evictStale(java.util.Map<String, ModelDescriptor> current) {
        java.util.Set<ModelDescriptor> live = new java.util.HashSet<>(current.values());
        for (java.util.Map.Entry<ModelDescriptor, ChatModel> e : cache.entrySet()) {
            if (!live.contains(e.getKey())) {
                cache.remove(e.getKey());
                if (e.getValue() instanceof AutoCloseable c) {
                    try {
                        c.close();
                    } catch (Exception ex) {
                        log.warn("[ChatModelFactory] 陈旧模型实例 close 失败: {}", ex.getMessage());
                    }
                }
            }
        }
    }

    public ChatModel obtain(ModelDescriptor descriptor) {
        return cache.computeIfAbsent(descriptor, d -> {
            log.info("[ChatModelFactory] 首次构建模型: key={}, provider={}, baseUrl={}",
                    d.key(), d.provider(), d.baseUrl());
            return create(d);
        });
    }

    private ChatModel create(ModelDescriptor d) {
        int timeout = d.timeoutSeconds() != null
                ? d.timeoutSeconds() : properties.getDefaultTimeoutSeconds();
        return switch (d.provider()) {
            case DASHSCOPE_NATIVE -> createDashScope(d, timeout);
            case OPENAI_COMPATIBLE -> createOpenAiCompatible(d, timeout);
        };
    }

    private ChatModel createDashScope(ModelDescriptor d, int timeoutSeconds) {
        DashScopeApi api = DashScopeApi.builder()
                .apiKey(resolveKey(d))
                .restClientBuilder(restClientBuilder(timeoutSeconds))
                .webClientBuilder(webClientBuilder(timeoutSeconds))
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
        // BX-4a：enable-thinking 显式接线（qwen3.8 系服务端默认开思考；null=不发送=旧行为）
        if (d.enableThinking() != null) {
            options.enableThinking(d.enableThinking());
        }
        // audit(BX-2)：multi-model 显式接线——qwen3.8 系仅由 multimodal-generation 端点服务，
        // SDK multiModel 标志缺省 false 走 text-generation 端点即 400 "url error"（实弹探针实证）；
        // null=不发送=旧行为
        if (d.multiModel() != null) {
            options.multiModel(d.multiModel());
        }
        DashScopeChatOptions defaults = options.build();
        ChatModel raw = DashScopeChatModel.builder()
                .dashScopeApi(api)
                .defaultOptions(defaults)
                .build();
        // audit(BX-2 续)：multiModel/enableThinking 声明模型包缺省回填装饰器
        // （SDK createRequest 对 runtime options 整体接管，default 两字段会被丢弃）
        if (d.multiModel() != null || d.enableThinking() != null) {
            return new OptionsBackfillChatModel(raw, defaults);
        }
        return raw;
    }

    private ChatModel createOpenAiCompatible(ModelDescriptor d, int timeoutSeconds) {
        OpenAiApi api = OpenAiApi.builder()
                // M8-9g：OpenAI 兼容端点规范化，避免结尾 /v1 被客户端再次追加导致 /v1/v1 404
                .baseUrl(normalizeOpenAiBaseUrl(d.baseUrl()))
                .apiKey(resolveKey(d))
                .restClientBuilder(restClientBuilder(timeoutSeconds))
                .webClientBuilder(webClientBuilder(timeoutSeconds))
                .build();
        OpenAiChatOptions.Builder options = OpenAiChatOptions.builder().model(d.key());
        if (d.temperature() != null) {
            options.temperature(d.temperature());
        }
        if (d.maxTokens() != null) {
            options.maxTokens(d.maxTokens());
        }
        return OpenAiChatModel.builder()
                .openAiApi(api)
                .defaultOptions(options.build())
                .build();
    }

    /**
     * M8-9g：OpenAI 兼容 baseUrl 规范化。
     *
     * <p>Spring AI OpenAiApi 会在 baseUrl 后自动追加 {@code /v1/chat/completions}，
     * 若配置里已带结尾 {@code /v1}（如 DashScope compatible-mode/v1）会拼出
     * {@code /v1/v1/chat/completions} 导致 404。这里统一去掉结尾 {@code /v1}
     * （同时容忍结尾斜杠），使 {@code .../compatible-mode/v1} 与
     * {@code .../compatible-mode} 等价。</p>
     *
     * @return 规范化后的 baseUrl（null/空原样返回）
     */
    public static String normalizeOpenAiBaseUrl(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return baseUrl;
        }
        String url = baseUrl.trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        if (url.endsWith("/v1")) {
            url = url.substring(0, url.length() - 3);
        }
        return url.isEmpty() ? baseUrl : url;
    }

    private String resolveKey(ModelDescriptor d) {
        if (d.apiKeyEnv() == null || d.apiKeyEnv().isBlank()) {
            throw new GatewayException("模型 " + d.key() + " 未配置 apiKeyEnv");
        }
        String value = environment != null ? environment.getProperty(d.apiKeyEnv()) : null;
        if (value == null || value.isBlank()) {
            value = System.getenv(d.apiKeyEnv());
        }
        if (value == null || value.isBlank()) {
            throw new GatewayException("模型 " + d.key() + " 的 API Key 环境变量缺失: " + d.apiKeyEnv());
        }
        return value;
    }

    private static RestClient.Builder restClientBuilder(int timeoutSeconds) {
        // BW-8④：Simple→JdkClient（java.net.http 通道）；连接/读超时保持现值
        java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(timeoutSeconds))
                .build();
        org.springframework.http.client.JdkClientHttpRequestFactory factory =
                new org.springframework.http.client.JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(Duration.ofSeconds(timeoutSeconds));
        return RestClient.builder().requestFactory(factory);
    }

    private static WebClient.Builder webClientBuilder(int timeoutSeconds) {
        return GatewayWebClients.webClientBuilder(timeoutSeconds);
    }
}
