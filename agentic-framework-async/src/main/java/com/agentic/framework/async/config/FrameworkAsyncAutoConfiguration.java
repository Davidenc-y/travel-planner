package com.agentic.framework.async.config;

import com.agentic.framework.async.core.AgenticExecutors;
import com.agentic.framework.async.core.ExecutorRegistry;
import com.agentic.framework.async.core.ExecutorRegistryLifecycle;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 框架异步装配（BE-3 壳，BF-1 实质化，BG-1 条件化；装配风格参照
 * spring-boot-autoconfigure:RedisAutoConfiguration——E-70 禁偏离自行设计）。
 *
 * <p>容器面盘点：AgenticExecutors/ExecutorRegistry 为纯静态工具类（无需容器注册），
 * 唯一容器 bean 为停机钩子 ExecutorRegistryLifecycle——经 AutoConfiguration.imports 自动装配，
 * 消费方扫描面扩展（com.agentic.framework.async）仅为 belt-and-braces 双通道保底。</p>
 *
 * <p>类级条件由复合注解 {@link ConditionalOnAgenticAsync} 统一承载（E-73）：类路径
 * jakarta.annotation.PreDestroy + {@code agentic.async.enabled}（原 agentic.framework.async
 * 键自 BF-9 引入以来全仓零引用，键面随 E-71 前缀方案统一为 agentic.async，
 * matchIfMissing 语义不变）。</p>
 */
@AutoConfiguration
@ConditionalOnAgenticAsync
@EnableConfigurationProperties(AgenticAsyncProperties.class)
public class FrameworkAsyncAutoConfiguration {

    /**
     * 线程池注册表停机钩子：上下文关闭时对全部已注册池执行幂等 shutdown（观测+优雅停机收口）。
     *
     * <p>何时生效：{@code agentic.async.enabled} 缺省或为 true，且上下文无自定义
     * ExecutorRegistryLifecycle bean。如何覆盖：业务侧自行声明同类型 @Bean 即可让位
     * （@ConditionalOnMissingBean 保护，参照 RedisAutoConfiguration 的缺省 bean 语义）。</p>
     */
    @Bean
    @ConditionalOnMissingBean
    public ExecutorRegistryLifecycle executorRegistryLifecycle() {
        return new ExecutorRegistryLifecycle();
    }

    /**
     * 健康探针嵌套装配：仅当 actuator 在类路径时注册（消费方无 actuator 不受累），
     * 快照明细按 agentic.async.health-detail-limit 截断（注册表只读面，零 IO 恒 UP）。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.boot.actuate.health.HealthIndicator")
    static class AsyncHealthConfiguration {

        @Bean
        @ConditionalOnMissingBean
        @ConditionalOnClass(name = "org.springframework.boot.actuate.health.HealthIndicator")
        public AgenticAsyncHealthIndicator agenticAsyncHealthIndicator(AgenticAsyncProperties properties) {
            return new AgenticAsyncHealthIndicator(properties.getHealthDetailLimit());
        }
    }
}
