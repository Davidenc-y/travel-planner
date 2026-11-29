package com.travel.domain.config.dashscope;

import com.agentic.framework.gateway.spi.LegacyModelProvider;
import com.alibaba.cloud.ai.dashscope.api.DashScopeApi;
import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatModel;
import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatOptions;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;
import java.util.List;

/**
 * CV-H1①：DashScope legacy 回退模型构造（原框架 LegacyModelFallbackConfig.buildModel
 * 整体迁出=业务侧承载；键链/装配细节全部业务域）。
 *
 * <p>键链：{@code spring.ai.dashscope.api-key} → {@code DASHSCOPE_API_KEY}
 * （CE-E2② validateOrThrow fail-fast 语义迁入承载）。</p>
 */
@Slf4j
@Component
public class DashScopeLegacyModelProvider implements LegacyModelProvider {

    @Value("${spring.ai.dashscope.api-key:${DASHSCOPE_API_KEY:}}")
    private String apiKey;

    @Override
    public String type() {
        return "dashscope";
    }

    @Override
    public List<String> resolveApiKeyCandidates() {
        return List.of("spring.ai.dashscope.api-key", "DASHSCOPE_API_KEY");
    }

    /** CE-E2②：fail-fast——键缺失=明确报错（替代"必然 401 的 bean"；语义自框架迁入承载）。 */
    @Override
    public void validateOrThrow() {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException(
                    "回退链 api-key 缺失（spring.ai.dashscope.api-key / DASHSCOPE_API_KEY）——"
                            + "显式回滚 model-registry 时必须提供 api-key（env 或 yml）");
        }
    }

    @Override
    public ChatModel buildModel(String modelName, double temperature, int maxTokens,
                                double topP, long timeoutSeconds, boolean multimodal) {
        DashScopeApi api = DashScopeApi.builder()
                .apiKey(apiKey)
                .restClientBuilder(buildRestClientBuilder(timeoutSeconds))
                .webClientBuilder(buildWebClientBuilder(timeoutSeconds))
                .build();
        log.warn("[ModelFallback/DashScope] legacy 回退模型构造: model={}", modelName);
        return DashScopeChatModel.builder()
                .dashScopeApi(api)
                .defaultOptions(DashScopeChatOptions.builder()
                        .model(modelName)
                        .temperature(temperature)
                        .maxToken(maxTokens)
                        .topP(topP)
                        // BX-4b（R1-5）：兜底路径同样显式关思考（qwen3.8 系服务端默认开）
                        .enableThinking(false)
                        // CJ-C6：multimodal 端点判定结果由框架传入（前缀族=业务 yml 承载）
                        .multiModel(multimodal)
                        .build())
                .build();
    }

    private RestClient.Builder buildRestClientBuilder(long timeoutSeconds) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout((int) Duration.ofSeconds(timeoutSeconds).toMillis());
        factory.setReadTimeout((int) Duration.ofSeconds(timeoutSeconds).toMillis());
        return RestClient.builder().requestFactory(factory);
    }

    private WebClient.Builder buildWebClientBuilder(long timeoutSeconds) {
        return com.agentic.framework.gateway.core.GatewayWebClients.webClientBuilder(timeoutSeconds);
    }
}
