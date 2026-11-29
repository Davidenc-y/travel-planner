package com.agentic.framework.stream.config;

import com.agentic.framework.stream.cancellation.CancellationTurnStateMachine;
import com.agentic.framework.stream.cancellation.RedisTurnCancellationBroadcaster;
import com.agentic.framework.stream.cancellation.TurnCancellationBroadcaster;
import com.agentic.framework.stream.cancellation.TurnCancellationSubscriber;
import com.agentic.framework.stream.cancellation.registry.TurnCancellationRegistry;
import com.agentic.framework.stream.cancellation.registry.TurnCancellationSweeper;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * CL-D3：取消链装配试点（@Component→@Bean 迁移；独立 AutoConfig=BE-5b"主 AutoConfig
 * 零 service @Bean"审计约束语义不碰）。原 5 类 @Component 组件扫描退役；bean 面
 * （名/类型/条件）由 CancellationBeanSnapshotTest 快照逐字节比对锁定。
 *
 * <p>@AutoConfigureAfter(RedisAutoConfiguration)=RedisTemplate/ConnectionFactory 依赖面
 * （R33 依赖桩清单镜像：RedisTemplate/Jackson/StreamProperties/ConnectionFactory）。</p>
 */
@AutoConfiguration  // CV-H2①：装配合规（Boot 3.5 无 proxyBeanMethods 元素=javap 实锚；类内零 @Bean 互调已验）
@Import(com.agentic.framework.stream.cancellation.ChatCancellationPubSubConfig.class)  // CM-E12a：marker 扫描面收口（planning ChatStreamMarker 根包扫 cancellation 子包=既有 planning-only 面；knowledge/gateway 无扫描=新增承载，redis 面在库）
@ConditionalOnAgenticStream
@ConditionalOnClass(name = "org.springframework.data.redis.core.StringRedisTemplate")  // CM-E12b：redis 面守卫（宿主无 redis=autoconfig 静默跳过）
@AutoConfigureAfter(name = "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration")
public class FrameworkCancellationAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public CancellationTurnStateMachine cancellationTurnStateMachine() {
        return new CancellationTurnStateMachine();
    }

    @Bean
    @ConditionalOnMissingBean
    public TurnCancellationRegistry turnCancellationRegistry() {
        return new TurnCancellationRegistry();
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "agentic.chat.cancellation", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public RedisTurnCancellationBroadcaster redisTurnCancellationBroadcaster(
            StringRedisTemplate stringRedisTemplate,
            com.agentic.framework.stream.cancellation.ChatCancellationPubSubProperties properties,
            ObjectMapper objectMapper) {
        return new RedisTurnCancellationBroadcaster(stringRedisTemplate, properties, objectMapper);
    }

    @Bean
    @ConditionalOnMissingBean
    public TurnCancellationSubscriber turnCancellationSubscriber(
            TurnCancellationRegistry registry,
            com.agentic.framework.stream.cancellation.ChatCancellationPubSubProperties properties,
            ObjectMapper objectMapper,
            org.springframework.beans.factory.ObjectProvider<com.agentic.framework.stream.cancellation.CancellationObservabilityPort> observerProvider) {
        return new TurnCancellationSubscriber(registry, properties, objectMapper, observerProvider);
    }

    @Bean
    @ConditionalOnMissingBean
    public TurnCancellationSweeper turnCancellationSweeper(
            TurnCancellationRegistry registry,
            com.agentic.framework.stream.config.AgenticStreamProperties properties) {
        return new TurnCancellationSweeper(registry, properties);
    }
}
