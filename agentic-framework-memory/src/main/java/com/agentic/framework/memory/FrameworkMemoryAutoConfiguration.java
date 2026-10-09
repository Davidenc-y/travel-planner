package com.agentic.framework.memory;

import com.agentic.framework.memory.config.LlmGovernor;
import com.agentic.framework.memory.shortterm.RedisSummaryStoreAdapter;
import com.agentic.framework.memory.shortterm.ShortTermMemoryProperties;
import com.agentic.framework.memory.shortterm.WindowComposer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 框架记忆装配（BE-10b 壳，BF-4 实质化；装配风格参照
 * spring-boot-autoconfigure:RedisAutoConfiguration——E-70 禁偏离自行设计）。
 *
 * <p>容器面：原 com.travel.memory 移动件四 bean（LlmGovernor/RedisSummaryStoreAdapter/
 * WindowComposer/ShortTermMemoryProperties）BF-4 起经本类 imports 通道注册（原先随
 * MemoryModuleMarker 扫描锚覆盖，包名中立化后扫描锚不再触及）；新包侧 5 bean
 * （RagQualityCounters/ChatBreakpointStore/三 Chat*Properties）仍走 FrameworkMemoryMarker
 * 扫描锚，@Bean 化留 BF-9 评估。消费方扫描面扩展仅为 belt-and-braces 双通道保底。</p>
 */
@AutoConfiguration
@ConditionalOnProperty(prefix = "agentic.framework.memory", name = "enabled", havingValue = "true", matchIfMissing = true)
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
            @Value("${travel.llm.background-max-concurrent:2}") int maxConcurrent,
            @Value("${travel.llm.acquire-timeout-ms:5000}") long acquireTimeoutMs) {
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
}
