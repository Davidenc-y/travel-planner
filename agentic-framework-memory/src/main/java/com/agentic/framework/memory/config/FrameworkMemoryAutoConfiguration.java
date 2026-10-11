package com.agentic.framework.memory.config;

import com.agentic.framework.memory.config.LlmGovernor;
import com.agentic.framework.memory.sessionstore.SessionStorePort;
import com.agentic.framework.memory.shortterm.RedisSummaryStoreAdapter;
import com.agentic.framework.memory.shortterm.ShortTermMemoryProperties;
import com.agentic.framework.memory.shortterm.WindowComposer;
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
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 框架记忆装配（BE-10b 壳，BF-4 实质化，BG-4b 条件化；装配风格参照
 * spring-boot-autoconfigure:RedisAutoConfiguration——E-70 禁偏离自行设计）。
 *
 * <p>容器面：原 com.travel.memory 移动件四 bean（LlmGovernor/RedisSummaryStoreAdapter/
 * WindowComposer/ShortTermMemoryProperties）BF-4 起经本类 imports 通道注册（原先随
 * MemoryModuleMarker 扫描锚覆盖，包名中立化后扫描锚不再触及）；新包侧 5 bean
 * （RagQualityCounters/ChatBreakpointStore/三 Chat*Properties）仍走 FrameworkMemoryMarker
 * 扫描锚，@Bean 化留 BF-9 评估。消费方扫描面扩展仅为 belt-and-braces 双通道保底。</p>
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
     * SummaryStorePort 的 Redis 适配器（lua CAS 存摘要；暂无消费方 D-1 接线，编译绿门槛）。
     *
     * <p>何时生效：始终装配（类路径含 StringRedisTemplate）。如何覆盖：业务侧声明自己的
     * RedisSummaryStoreAdapter 类型 bean 或直接提供 SummaryStorePort 实现让位。</p>
     */
    @Bean
    @ConditionalOnMissingBean
    public RedisSummaryStoreAdapter redisSummaryStoreAdapter(StringRedisTemplate redisTemplate) {
        return new RedisSummaryStoreAdapter(redisTemplate);
    }

    /**
     * 短期记忆配置（{@code travel.memory.shortterm.*} 既有键绑定，键零触碰）。
     *
     * <p>何时生效：始终装配；类级 @ConfigurationProperties 经绑定后处理器生效（与注册通道无关）。
     * 如何覆盖：业务侧声明自己的 ShortTermMemoryProperties 类型 bean 即可让位。</p>
     */
    @Bean
    @ConditionalOnMissingBean
    public ShortTermMemoryProperties shortTermMemoryProperties() {
        return new ShortTermMemoryProperties();
    }

    /**
     * 窗口/token 域协作件：历史组装+轮数与 token 统计+按预算截断（依赖上条 Properties bean）。
     *
     * <p>何时生效：始终装配（ShortTermMemoryProperties 在上下文时注入）。如何覆盖：
     * 业务侧声明自己的 WindowComposer 类型 bean 即可让位。</p>
     */
    @Bean
    @ConditionalOnMissingBean
    public WindowComposer windowComposer(ShortTermMemoryProperties props) {
        return new WindowComposer(props);
    }

    /**
     * 健康探针嵌套装配：仅当 actuator 在类路径时注册（消费方无 actuator 不受累）；
     * SessionStorePort ping=只读存在性查询零写入面（BG-4b，见 AgenticMemoryHealthIndicator）。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.boot.actuate.health.HealthIndicator")
    static class MemoryHealthConfiguration {

        @Bean
        @ConditionalOnMissingBean
        @ConditionalOnClass(name = "org.springframework.boot.actuate.health.HealthIndicator")
        public AgenticMemoryHealthIndicator agenticMemoryHealthIndicator(ObjectProvider<SessionStorePort> sessionStoreProvider) {
            return new AgenticMemoryHealthIndicator(sessionStoreProvider);
        }
    }
}
