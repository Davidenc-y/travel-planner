package com.agentic.framework.etl.config;

import com.agentic.framework.etl.event.EventConsumerRegistry;
import com.agentic.framework.etl.event.RedisStreamEventBus;
import com.agentic.framework.etl.event.EventDlqStore;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 框架事件总线装配（CH-C1④）：EventBus 家族三件（RedisStreamEventBus/EventDlqStore/
 * EventConsumerRegistry）注册自宿主窄包扫描（{@code scanBasePackages="com.agentic.framework.etl.event"}，
 * CG-D2 boot 冒烟补丁）迁 AutoConfiguration imports 通道——宿主扫描面退役（E-63 中性化收尾：
 * 框架 bean 注册不再依赖业务宿主扫描宽度）。
 *
 * <p>行为等价：原扫描面=无条件注册三 bean；本装配仅以类路径 StringRedisTemplate 为条件
 * （宿主无 Redis=原扫描面同样装配失败），注册不挂 agentic.etl.enabled 门（与扫描面语义一致，
 * ETL 开关不约束事件总线）。R12 判例第 4 实锚：{@code @ConditionalOnBean(StringRedisTemplate)}
 * 顺序敏感——类级 {@code @AutoConfigureAfter(RedisAutoConfiguration)} 必须声明。</p>
 *
 * <p>WritebackEventPublisher 属业务语义件，CH-C1① 已回迁 travel-planning.event（不在本装配）。</p>
 */
@AutoConfiguration
@AutoConfigureAfter(RedisAutoConfiguration.class)
@ConditionalOnClass(StringRedisTemplate.class)
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(prefix = "agentic.etl.eventbus", name = "enabled", havingValue = "true", matchIfMissing = true) // CV-H2③：可配置关闭（缺省恒开语义保持）
public class FrameworkEventBusAutoConfiguration {

    /**
     * 事件总线三件嵌套装配：宿主带 StringRedisTemplate 时注册（键派生需 Environment，
     * 由宿主 Environment 注入）。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBean(StringRedisTemplate.class)
    static class EventBusConfiguration {

        @Bean
        @ConditionalOnMissingBean
        public RedisStreamEventBus redisStreamEventBus(StringRedisTemplate redisTemplate, Environment environment) {
            return new RedisStreamEventBus(redisTemplate, environment);
        }

        @Bean
        @ConditionalOnMissingBean
        public EventDlqStore writebackDlqStore(StringRedisTemplate redisTemplate, Environment environment) {
            return new EventDlqStore(redisTemplate, environment);
        }

        @Bean
        @ConditionalOnMissingBean
        public EventConsumerRegistry eventConsumerRegistry() {
            return new EventConsumerRegistry();
        }
    }
}
