package com.agentic.framework.gateway.config;

import com.agentic.framework.gateway.core.ChatModelFactory;
import com.agentic.framework.gateway.core.ModelProperties;
import com.agentic.framework.gateway.core.ModelProviderType;
import com.agentic.framework.gateway.core.ModelRegistry;
import com.agentic.framework.gateway.route.RoleRoutingChatModel;
import com.agentic.framework.gateway.route.RoleRoutingStrategy;
import com.agentic.framework.gateway.guard.ModelCircuitGuard;
import com.agentic.framework.gateway.guard.LLMBudgetGuard;
import com.agentic.framework.gateway.spi.RoutingStrategy;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationPropertiesBinding;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.convert.converter.Converter;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * M7：模型网关自动装配。
 *
 * <p>条件：{@code travel.ai.model-registry.enabled=true} 才装配；false/缺失时不产生任何
 * 网关 Bean，消费方（Batch 2 删除 AiModelConfig 前）保持旧三 Bean 行为——回滚开关。
 * Bean 语义与旧 AiModelConfig 完全同名同构：{@code chatModel}(@Primary) 与
 * {@code lightModel}，全部 @Qualifier 注入点零改动；contentModel 因零消费者不再注册。</p>
 */
@Configuration
@ConditionalOnProperty(prefix = "travel.ai.model-registry", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(ModelProperties.class)
public class GatewayAutoConfig {

    @Bean
    public ModelRegistry modelRegistry(ModelProperties properties, Environment environment) {
        return new ModelRegistry(properties, environment);
    }

    @Bean
    public ChatModelFactory chatModelFactory(ModelProperties properties, Environment environment) {
        return new ChatModelFactory(properties, environment);
    }

    /** M10-2c：模型维度熔断 Guard（所有角色路由共享同一个 Registry）。 */
    @Bean
    public ModelCircuitGuard modelCircuitGuard(
            @Value("${travel.ai.model-circuit.enabled:true}") boolean enabled,
            @Value("${travel.ai.model-circuit.failure-threshold:5}") int failureThreshold,
            @Value("${travel.ai.model-circuit.open-ms:60000}") long openMs) {
        return new ModelCircuitGuard(enabled, failureThreshold, openMs);
    }

    /**
     * E-55（2026-09-29）：LLM token 预算硬闸（默认 true=用户授权的保护性行为变更，事故后立规）。
     * 小时 60 万+日 300 万双层；382 万/时的事故形态将被截断在 60 万。调整仅经 Nacos 显式配置。
     * AI-3a：可选 Redis 共享层（redis-enabled 默认 false=E-33 进程内现状零变化；true=多实例共享口径）。
     */
    @Bean
    public LLMBudgetGuard llmBudgetGuard(
            @Value("${travel.ai.budget.enabled:true}") boolean enabled,
            @Value("${travel.ai.budget.daily-tokens:3000000}") long dailyTokens,
            @Value("${travel.ai.budget.hourly-tokens:600000}") long hourlyTokens,
            @Value("${travel.ai.budget.redis-enabled:false}") boolean redisEnabled,
            ObjectProvider<StringRedisTemplate> redisProvider) {
        return new LLMBudgetGuard(enabled, dailyTokens, hourlyTokens, redisEnabled, redisProvider);
    }

    @Bean
    @Primary
    public ChatModel chatModel(ModelRegistry registry, ChatModelFactory factory,
                               ModelCircuitGuard modelCircuitGuard, LLMBudgetGuard budgetGuard) {
        return new RoleRoutingChatModel("main", registry, factory, modelCircuitGuard, budgetGuard);
    }

    @Bean("lightModel")
    public ChatModel lightModel(ModelRegistry registry, ChatModelFactory factory,
                                ModelCircuitGuard modelCircuitGuard, LLMBudgetGuard budgetGuard) {
        return new RoleRoutingChatModel("light", registry, factory, modelCircuitGuard, budgetGuard);
    }

    /** BI-2：RoutingStrategy 生产 implements 注册（E-81 ≥1 活化；开关语义同上）。 */
    @Bean
    @ConditionalOnProperty(prefix = "agentic.gateway", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public RoleRoutingStrategy roleRoutingStrategy(ModelRegistry registry) {
        return new RoleRoutingStrategy(registry);
    }

    /**
     * BI-2：路由 SPI 收集点（E-81；BI-4 起=BG/RagDispatcher 同款 E-72 标准两步：
     * Spring 原生 Map 注入（beanName→实例，自引用排除）→ name() 业务键 re-key 出收集点，
     * 消费方注入本 Map 即得 name() 键，无需再感知 beanName）。挂 agentic.gateway.enabled
     * 总开关（BI-1 声明面接线，缺省 true=现状等价）；既有 chatModel/lightModel Bean 图零触碰。
     */
    @Bean
    @ConditionalOnProperty(prefix = "agentic.gateway", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public Map<String, RoutingStrategy> routingStrategyMap(
            Map<String, RoutingStrategy> strategiesByBeanName) {
        return strategiesByBeanName.values().stream()
                .collect(Collectors.toMap(RoutingStrategy::name, Function.identity()));
    }

    /** yml provider 值（dashscope/dashscope-native/openai/openai-compatible）→ 枚举绑定。 */
    @Bean
    @ConfigurationPropertiesBinding
    public Converter<String, ModelProviderType> modelProviderTypeConverter() {
        return ModelProviderType::parse;
    }
}
