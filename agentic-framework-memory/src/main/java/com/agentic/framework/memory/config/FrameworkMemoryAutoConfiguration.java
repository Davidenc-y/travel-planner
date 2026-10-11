package com.agentic.framework.memory.config;

import com.agentic.framework.memory.config.LlmGovernor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;

// BG-5 过渡期披露（方案 §六 P1）：本点为 @Value 嵌套默认值双读——agentic.* 新键优先，travel.* 旧键兜底；与 AgenticXxxProperties 类为不同决策点，同一决策点禁混用两种机制。
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 框架记忆装配（BE-10b 壳，BF-4 实质化，BG-4b 条件化；装配风格参照
 * spring-boot-autoconfigure:RedisAutoConfiguration——E-70 禁偏离自行设计）。
 *
 * <p>容器面（BK-4a/4b）：knowledge 包+会话域三包（pipeline/sessionstore/shortterm）
 * 已迁 travel-memory，业务侧 @Component 扫描承接（RedisSummaryStoreAdapter/
 * WindowComposer/ShortTermMemoryProperties/ChatBreakpointStore/三 Chat*Properties
 * 等原位恢复或随包落位）；本类余 LlmGovernor 装配+健康指示器嵌套装配。</p>
 *
 * <p>类级条件由复合注解 {@link ConditionalOnAgenticMemory} 统一承载（E-73）：类路径
 * StringRedisTemplate + {@code agentic.memory.enabled}（原 agentic.framework.memory 键自
 * BF-9 引入以来全仓零引用，键面随 E-71 前缀方案统一为 agentic.memory，matchIfMissing
 * 语义不变）。既有 {@code travel.memory.shortterm.*}/{@code travel.llm.*} 键零触碰
 * （@Value 直读点留 BG-5 兼容层统一）。</p>
 */
@AutoConfiguration
@ConditionalOnAgenticMemory
@EnableConfigurationProperties(AgenticMemoryProperties.class)
public class FrameworkMemoryAutoConfiguration {

    /**
     * LLM 后台调用并发治理：信号量许可限制同时进行的后台 LLM 调用数（F22 教训）。
     *
     * <p>何时生效：始终装配（上下文无自定义 LlmGovernor bean 时）；{@code travel.llm.*}
     * 既有键读缺省值（键零触碰）。如何覆盖：业务侧声明自己的 LlmGovernor bean 即可让位。</p>
     */
    @Bean
    @ConditionalOnMissingBean
    public LlmGovernor llmGovernor(
            @Value("${agentic.memory.llm.background-max-concurrent:${travel.llm.background-max-concurrent:2}}") int maxConcurrent,
            @Value("${agentic.memory.llm.acquire-timeout-ms:${travel.llm.acquire-timeout-ms:5000}}") long acquireTimeoutMs) {
        return new LlmGovernor(maxConcurrent, acquireTimeoutMs);
    }

    /**
     * 健康探针嵌套装配：仅当 actuator 在类路径时注册（消费方无 actuator 不受累）；
     * BK-4b：SessionStorePort 随会话域迁 travel-memory，探测目标改 AgenticMemoryProperties
     * 装配面（存在性语义，缺失态=unknown 形态沿用；SessionStorePort 的 Redis ping 随实现
     * 归业务侧健康面）。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.boot.actuate.health.HealthIndicator")
    static class MemoryHealthConfiguration {

        @Bean
        @ConditionalOnMissingBean
        @ConditionalOnClass(name = "org.springframework.boot.actuate.health.HealthIndicator")
        public AgenticMemoryHealthIndicator agenticMemoryHealthIndicator(ObjectProvider<AgenticMemoryProperties> memoryPropertiesProvider) {
            return new AgenticMemoryHealthIndicator(memoryPropertiesProvider);
        }
    }
}
