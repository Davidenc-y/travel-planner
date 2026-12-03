package com.agentic.framework.gateway.config;

import com.agentic.framework.gateway.config.AgenticGatewayProperties;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import com.agentic.framework.gateway.core.ChatModelFactory;
import com.agentic.framework.gateway.core.ModelProviderType;
import com.agentic.framework.gateway.core.ModelRegistry;
import com.agentic.framework.gateway.route.RoleRoutingChatModel;
import com.agentic.framework.gateway.route.RoleRoutingStrategy;
import com.agentic.framework.gateway.guard.ModelCircuitGuard;
import com.agentic.framework.gateway.guard.LLMBudgetGuard;
import com.agentic.framework.gateway.spi.RoutingStrategy;
import com.agentic.framework.core.AgenticNamespace;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.ConfigurationPropertiesBinding;
import org.springframework.beans.factory.ObjectProvider;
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
 * LLM 网关装配化总开关（BE-4 壳，BF-5 归位 com.agentic.framework.gateway；E-63 防双注册）。
 *
 * <p>既有装配原样保留：{@code com.agentic.framework.gateway.config.GatewayAutoConfig}
 * （{@code agentic.ai.model-registry.enabled} 门控+@EnableConfigurationProperties+@Bean 实质化，
 * 经 planning/knowledge @Import 注册——BF-5 勘查修正：BE-4 javadoc「组件扫描注册」实为
 * @Import 注册）；本壳仅叠加 {@code agentic.framework.llm.enabled} 总开关（缺省 true=现状等价，
 * BE 既有 agentic.* 键零触碰），为框架对外发布批的真实装配迁移提供主闸门。
 * 零 @Bean 零 @Import——对既有 @Configuration 做 @Import 即双注册（E-63 禁止，BE-4 辩证裁定遵从）。</p>
 *
 * <p>BI-1（E-73）：改名后本模块纳入 agentic-framework-* 条件装配守卫，类级补
 * {@code @ConditionalOnClass(ChatModel)}——spring-ai 为本模块硬编译依赖，条件恒真，装配语义不变。</p>
 */
@AutoConfiguration
@Import(LegacyModelFallbackConfig.class)  // CM-E12a：未登记 @Configuration 收口（此前 gateway 包零扫描=全宿主零装配面）
@ConditionalOnClass(name = "org.springframework.ai.chat.model.ChatModel")
@ConditionalOnProperty(prefix = "agentic.gateway", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties({AgenticGatewayProperties.class, AgenticGatewayModelProperties.class}) // CV-H2⑥：护栏 properties 随行（双链共享读取面）
public class AiGatewayAutoConfiguration {
    // CV-H2⑥：护栏 bean=Legacy 链与注册表链都装配（移出 ModelGatewayAssembly 注册表门控面）
    /** M10-2c：模型维度熔断 Guard（所有角色路由共享同一个 Registry）；CL-A2=enabled 逐调用读（rebind 热更），熔断参数保持构造期。 */
    @Bean
    @ConditionalOnMissingBean
    public ModelCircuitGuard modelCircuitGuard(AgenticGatewayModelProperties properties) {
        var circuit = properties.getModelCircuit();
        return new ModelCircuitGuard(() -> properties.getModelCircuit().isEnabled(),
                circuit.getFailureThreshold(), circuit.getWindowMs(), circuit.getOpenMs());
    }

    /** E-55：LLM token 预算硬闸（默认 true=用户授权的保护性行为变更）；AI-3a 可选 Redis 共享层；CL-A2=开关/限值逐调用读（rebind 热更）。 */
    @Bean
    @ConditionalOnMissingBean
    public LLMBudgetGuard llmBudgetGuard(
            AgenticGatewayModelProperties properties,
            Environment environment,
            ObjectProvider<StringRedisTemplate> redisProvider) {
        var budget = properties.getBudget();
        return new LLMBudgetGuard(properties::getBudget, budget.isRedisEnabled(), redisProvider,
                AgenticNamespace.resolve(environment));
    }


    // BF-5：包名中立化完成（E-66）；CE-E2① 键归位=总开关改 agentic.gateway.enabled（与
    // AgenticGatewayProperties 单源同键；R3-2 旧键全域零存在=直改安全，matchIfMissing 形态逐字同现）。
    // BJ-8b：GatewayAutoConfig 八 @Bean 实体熔入（M7 装配语义逐字迁移）——原 config/GatewayAutoConfig
    // @Configuration 删除，宿主 @Import 单条目手术（R19）后装配通道=本 AutoConfiguration（imports 主通道）。
    // BO-1：外层注册单化（E-103② 注册点降级）——ModelProperties 由 ModelGatewayAssembly 唯一注册，
    // 其消费者（ModelRegistry/ChatModelFactory @Bean）恰在同装配类内，绑定行为等价。

    /** M7：模型网关实质装配（agentic.ai.model-registry.enabled 门控原样；E-73 三注解补全）。 */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(prefix = "agentic.ai.model-registry", name = "enabled", havingValue = "true")
    @EnableConfigurationProperties(AgenticGatewayModelProperties.class) // 单装配面上下文（runner/业务 @Import 窄面）读取承载；外层=双链共享读取面
    static class ModelGatewayAssembly {

        @Bean
        @ConditionalOnMissingBean
        public ModelRegistry modelRegistry(AgenticGatewayModelProperties properties, Environment environment) {
            ModelRegistry registry = new ModelRegistry(properties.getModelRegistry(), environment);
            registry.setRoles(properties.getRoles()); // CV-H1②：角色集配置注入
            return registry;
        }

        @Bean
        @ConditionalOnMissingBean
        public ChatModelFactory chatModelFactory(AgenticGatewayModelProperties properties, Environment environment) {
            return new ChatModelFactory(properties.getModelRegistry(), environment);
        }

        /** CT-H3：Embedding 模型工厂（同壳同门控；@ConditionalOnMissingBean=容忍业务自定义）。 */
        @Bean
        @ConditionalOnMissingBean
        public com.agentic.framework.gateway.core.EmbeddingModelFactory embeddingModelFactory(
                AgenticGatewayModelProperties properties, Environment environment) {
            return new com.agentic.framework.gateway.core.EmbeddingModelFactory();
        }

        @Bean
        @Primary
        @ConditionalOnMissingBean(name = "chatModel")
        public ChatModel chatModel(RoutingStrategy routing, ChatModelFactory factory,
                                   ModelCircuitGuard modelCircuitGuard, LLMBudgetGuard budgetGuard) {
            return new RoleRoutingChatModel("main", routing, factory, modelCircuitGuard, budgetGuard);
        }

        @Bean("lightModel")
        @ConditionalOnMissingBean(name = "lightModel")
        public ChatModel lightModel(RoutingStrategy routing, ChatModelFactory factory,
                                    ModelCircuitGuard modelCircuitGuard, LLMBudgetGuard budgetGuard) {
            return new RoleRoutingChatModel("light", routing, factory, modelCircuitGuard, budgetGuard);
        }

        @Bean("midModel")
        @ConditionalOnMissingBean(name = "midModel")
        public ChatModel midModel(RoutingStrategy routing, ChatModelFactory factory,
                                  ModelCircuitGuard modelCircuitGuard, LLMBudgetGuard budgetGuard) {
            return new RoleRoutingChatModel("mid", routing, factory, modelCircuitGuard, budgetGuard);
        }

        /** BI-2：RoutingStrategy 生产 implements 注册（E-81 ≥1 活化）。 */
        @Bean
        @ConditionalOnMissingBean(RoutingStrategy.class)
        @ConditionalOnProperty(prefix = "agentic.gateway", name = "enabled",
                havingValue = "true", matchIfMissing = true)
        public RoleRoutingStrategy roleRoutingStrategy(ModelRegistry registry) {
            return new RoleRoutingStrategy(registry);
        }

        /* CL-D1：routingStrategyMap 收集点已删（全仓零消费者 grep 实锚=CB-3d 预留面清偿）；
         *  SPI 可插拔面由 RoleRoutingChatModel 构造注入承载（本类三 @Bean 传 routing）。 */

        /** CW-H3 P5：预算开启时 daily-tokens / hourly-tokens <= 0 启动期 fail-fast ISE。 */
        @Bean
        @ConditionalOnMissingBean(name = "aiBudgetFailFastValidator")
        public org.springframework.beans.factory.SmartInitializingSingleton aiBudgetFailFastValidator(
                org.springframework.core.env.Environment environment) {
            return () -> {
                boolean enabled = Boolean.parseBoolean(
                        environment.getProperty("agentic.ai.budget.enabled", "false"));
                if (!enabled) {
                    return;
                }
                long daily = Long.parseLong(
                        environment.getProperty("agentic.ai.budget.daily-tokens", "0"));
                long hourly = Long.parseLong(
                        environment.getProperty("agentic.ai.budget.hourly-tokens", "0"));
                if (daily <= 0 || hourly <= 0) {
                    throw new IllegalStateException(
                            "agentic.ai.budget.enabled=true requires daily-tokens>0 and hourly-tokens>0");
                }
            };
        }

        /** yml provider 值（dashscope/dashscope-native/openai/openai-compatible）→ 枚举绑定。 */
        @Bean
        @ConditionalOnMissingBean(name = "modelProviderTypeConverter")
        @ConfigurationPropertiesBinding
        public Converter<String, ModelProviderType> modelProviderTypeConverter() {
            return ModelProviderType::parse;
        }
    }

    /** CJ-C5：网关健康指示器装配（actuator optional 缺席=零装配；宿主总开关=类级
     *  agentic.gateway.enabled 条件已覆盖）。 */
    @org.springframework.boot.autoconfigure.condition.ConditionalOnClass(
            name = "org.springframework.boot.actuate.health.HealthIndicator")
    static class GatewayHealthConfig {
        @org.springframework.context.annotation.Bean
        @org.springframework.boot.autoconfigure.condition.ConditionalOnClass(
                name = "org.springframework.boot.actuate.health.HealthIndicator")
        public com.agentic.framework.gateway.health.AgenticGatewayHealthIndicator agenticGatewayHealthIndicator(
                org.springframework.beans.factory.ObjectProvider<com.agentic.framework.gateway.core.ModelRegistry> registryProvider,
                org.springframework.beans.factory.ObjectProvider<com.agentic.framework.gateway.guard.ModelCircuitGuard> guardProvider) {
            return new com.agentic.framework.gateway.health.AgenticGatewayHealthIndicator(registryProvider, guardProvider);
        }
    }
}
