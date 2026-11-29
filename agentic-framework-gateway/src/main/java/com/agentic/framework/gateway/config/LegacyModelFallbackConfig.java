package com.agentic.framework.gateway.config;

import com.agentic.framework.gateway.spi.LegacyModelProvider;
import java.util.List;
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
 * （DashScope 直连，模型名走旧键 {@code 迁移期旧键/light}），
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
@org.springframework.boot.autoconfigure.condition.ConditionalOnBean(LegacyModelProvider.class)
public class LegacyModelFallbackConfig {

    /** CV-H1①：键链=LegacyModelProvider SPI 承载（实现方业务侧；本类只留接口与注册） */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.beans.factory.ObjectProvider<LegacyModelProvider> legacyModelProvider;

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

    /** CJ-C6：legacy 回退路径 multimodal 端点判定开关——码默认 true=现 qwen3.8 前缀行为
     *  字节等价；宿主可覆盖 false=回退族一律走 text-generation（厂商族语义上收配置；
     *  框架域 agentic.ai.legacy.*，业务 yml 无需显式行；框架类读 agentic.* 合规）。 */
    @Value("${agentic.ai.legacy.multimodal-endpoint:true}")
    private boolean legacyMultimodalEndpoint;

    /** CE-E2②：fail-fast——回退激活时 api-key 空白或模型名未配即明确报错（替代"必然 401 的 bean"）。 */
    @jakarta.annotation.PostConstruct
    void failFastOnMissingConfiguration() {
        LegacyModelProvider provider = legacyModelProvider == null ? null : legacyModelProvider.getIfAvailable();
        if (provider == null) {
            throw new org.springframework.beans.factory.BeanCreationException(
                    "LegacyModelFallbackConfig",
                    "LegacyModelProvider 未注册（CV-H1①：键链/模型构造=业务侧实现承载）——"
                            + "显式回滚 model-registry 时宿主须提供厂商实现 bean");
        }
        provider.validateOrThrow();
        if ((mainModel == null || mainModel.isBlank()) || (lightModel == null || lightModel.isBlank())) {
            throw new org.springframework.beans.factory.BeanCreationException(
                    "LegacyModelFallbackConfig",
                    "回退链模型名未配置（agentic.ai.models.main/light）——厂商默认已撤销（CE-E2）");
        }
    }

    @Bean
    @Primary
    public ChatModel chatModel() {
        return provider().buildModel(mainModelName(), mainTemperature, mainMaxTokens, topP,
                llmTimeoutSeconds, multimodalEndpoint(legacyMultimodalEndpoint, mainModelName()));
    }

    @Bean("lightModel")
    public ChatModel lightModel() {
        return provider().buildModel(lightModelName(), lightTemperature, lightMaxTokens, topP,
                llmTimeoutSeconds, multimodalEndpoint(legacyMultimodalEndpoint, lightModelName()));
    }

    private LegacyModelProvider provider() {
        LegacyModelProvider p = legacyModelProvider == null ? null : legacyModelProvider.getIfAvailable();
        if (p == null) {
            throw new IllegalStateException("LegacyModelProvider 未注册（CV-H1①）");
        }
        return p;
    }

    private String lightModelName() {
        return lightModel;
    }

    private String mainModelName() {
        return mainModel;
    }

    /** CR-C3：multimodal 前缀配置化（键 agentic.ai.legacy.multimodal-model-prefixes，默认
     *  ["qwen3.8"]=原硬编码逐字等价；白名单④在案；yml 不落键）。 */
    /** CV-H1①：前缀缺省退役（qwen3.8=业务 yml 承载；框架缺省空=无前缀白名单面） */
    @org.springframework.beans.factory.annotation.Value(
            "${agentic.ai.legacy.multimodal-model-prefixes:}")
    private List<String> multimodalModelPrefixes;

    /** CR-C3：静态判定面数据源镜像（@Configuration bean @Value 注入→@PostConstruct 同步；
     *  默认=原硬编码=既有静态单测零涟漪）。 */
    static volatile List<String> multimodalModelPrefixesHolder = List.of();

    @jakarta.annotation.PostConstruct
    void syncMultimodalPrefixes() {
        multimodalModelPrefixesHolder = multimodalModelPrefixes == null || multimodalModelPrefixes.isEmpty()
                ? List.of() : List.copyOf(multimodalModelPrefixes);
    }

    /** CJ-C6：multimodal 端点判定（包级可见=单测两态直测面）——legacyMultimodalEndpoint
     *  开且模型名落配置化前缀族（CR-B2 前硬编码 qwen3.8；audit BX-2 语义保持）。 */
    static boolean multimodalEndpoint(boolean legacyEnabled, String modelName) {
        return modelName != null && legacyEnabled
                && multimodalModelPrefixesHolder.stream().anyMatch(modelName::startsWith);
    }

    // CV-H1①：DashScope 模型构造与 WebClient/RestClient 装配=业务侧 provider 承载（本类构造体已退役）
}
