package com.agentic.framework.gateway.config;

import com.alibaba.cloud.ai.dashscope.api.DashScopeApi;
import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatModel;
import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatOptions;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.client.reactive.JdkClientHttpConnector;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;

/**
 * M7 Batch 5（T28）：注册表关闭时的回滚兜底配置。
 *
 * <p>{@code agentic.ai.model-registry.enabled=false}（或缺失）时，本配置提供与旧
 * AiModelConfig 同名的 {@code chatModel}(@Primary) / {@code lightModel} Bean
 * （DashScope 直连，模型名走旧键 {@code travel.ai.models.main/light}），
 * 保证 Batch 2 删除 AiModelConfig 后回滚开关仍然成立。
 * contentModel 因零消费者不再提供。api-key 读取顺序兼容 local 配置：
 * {@code spring.ai.dashscope.api-key} → {@code DASHSCOPE_API_KEY}。
 * BV-5：回退路径仅注册 main/light；mid 缺席时 AgentModelResolver 降级到 main。
 * CE-E2②：fail-fast 去厂商默认——回退激活（model-registry.enabled=false）时 api-key
 * 空白或模型名未配 → BeanCreationException 明确报错（替代"必然 401 的 bean"；
 * R5-2：现网正配面走 application-chat.yml model-registry，本类仅显式回滚时激活）。</p>
 */
@Slf4j
@Configuration
@ConditionalOnProperty(prefix = "agentic.ai.model-registry", name = "enabled",
        havingValue = "false", matchIfMissing = true)
public class LegacyModelFallbackConfig {

    @Value("${spring.ai.dashscope.api-key:${DASHSCOPE_API_KEY:}}")
    private String apiKey;

    /** CE-E2②：去厂商默认——缺省空=启动 fail-fast（原 qwen3.8-max/qwen-flash 字面撤销） */
    @Value("${agentic.ai.models.main:}")
    private String mainModel;

    /** CE-E2②：去厂商默认（同上） */
    @Value("${agentic.ai.models.light:}")
    private String lightModel;

    /** BW-8⑤：回退链五参数化（默认=原硬编码现值；键显式赋值即回退） */
    @Value("${agentic.ai.fallback.main-temperature:0.7}")
    private double mainTemperature;
    @Value("${agentic.ai.fallback.main-max-tokens:4000}")
    private int mainMaxTokens;
    @Value("${agentic.ai.fallback.light-temperature:0.5}")
    private double lightTemperature;
    @Value("${agentic.ai.fallback.light-max-tokens:2000}")
    private int lightMaxTokens;
    @Value("${agentic.ai.fallback.top-p:0.9}")
    private double topP;

    /** 单次 LLM 调用超时（秒），沿用旧 F24 硬性退出边界。 */
    @Value("${agentic.ai.timeout.seconds:120}")
    private long llmTimeoutSeconds;

    /** CE-E2②：fail-fast——回退激活时 api-key 空白或模型名未配即明确报错（替代"必然 401 的 bean"）。 */
    @jakarta.annotation.PostConstruct
    void failFastOnMissingConfiguration() {
        if (apiKey == null || apiKey.isBlank()) {
            throw new org.springframework.beans.factory.BeanCreationException(
                    "LegacyModelFallbackConfig",
                    "回退链 api-key 缺失（spring.ai.dashscope.api-key / DASHSCOPE_API_KEY）——"
                            + "显式回滚 model-registry 时必须提供 api-key（env 或 yml）");
        }
        if ((mainModel == null || mainModel.isBlank()) || (lightModel == null || lightModel.isBlank())) {
            throw new org.springframework.beans.factory.BeanCreationException(
                    "LegacyModelFallbackConfig",
                    "回退链模型名未配置（agentic.ai.models.main/light）——厂商默认已撤销（CE-E2）");
        }
    }

    @Bean
    @Primary
    public ChatModel chatModel() {
        return buildModel(mainModel, mainTemperature, mainMaxTokens);
    }

    @Bean("lightModel")
    public ChatModel lightModel() {
        return buildModel(lightModel, lightTemperature, lightMaxTokens);
    }

    private ChatModel buildModel(String modelName, double temperature, int maxToken) {
        DashScopeApi api = DashScopeApi.builder()
                .apiKey(apiKey)
                .restClientBuilder(buildRestClientBuilder())
                .webClientBuilder(buildWebClientBuilder())
                .build();
        log.warn("[ModelFallback] 模型注册表未启用，使用旧配置直连 DashScope: main={}, light={}",
                mainModel, lightModel);
        return DashScopeChatModel.builder()
                .dashScopeApi(api)
                .defaultOptions(DashScopeChatOptions.builder()
                        .model(modelName)
                        .temperature(temperature)
                        .maxToken(maxToken)
                        .topP(topP)
                        // BX-4b（R1-5）：兜底路径同样显式关思考（qwen3.8 系服务端默认开）
                        .enableThinking(false)
                        // audit(BX-2)：主档默认 qwen3.8-max 仅由 multimodal 端点服务——multiModel 缺省 false 走
                        // text-generation 即 400；light 默认 qwen-flash 恰相反。按模型名前缀判定（兜底路径唯一可行面）
                        .multiModel(modelName != null && modelName.startsWith("qwen3.8"))
                        .build())
                .build();
    }

    private RestClient.Builder buildRestClientBuilder() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout((int) Duration.ofSeconds(llmTimeoutSeconds).toMillis());
        factory.setReadTimeout((int) Duration.ofSeconds(llmTimeoutSeconds).toMillis());
        return RestClient.builder().requestFactory(factory);
    }

    private WebClient.Builder buildWebClientBuilder() {
        return com.agentic.framework.gateway.core.GatewayWebClients.webClientBuilder(llmTimeoutSeconds);
    }
}
