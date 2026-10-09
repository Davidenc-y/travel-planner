package com.agentic.framework.async;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

/**
 * 框架异步装配（BE-3 壳，BF-1 实质化；装配风格参照
 * spring-boot-autoconfigure:RedisAutoConfiguration——E-70 禁偏离自行设计）。
 *
 * <p>容器面盘点：TravelExecutors/ExecutorRegistry 为纯静态工具类（无需容器注册），
 * 唯一容器 bean 为停机钩子 ExecutorRegistryLifecycle——经 AutoConfiguration.imports 自动装配，
 * 消费方扫描面扩展（com.agentic.framework.async）仅为 belt-and-braces 双通道保底。</p>
 */
@AutoConfiguration
@ConditionalOnProperty(prefix = "agentic.framework.async", name = "enabled", havingValue = "true", matchIfMissing = true)
public class FrameworkAsyncAutoConfiguration {

    /**
     * 线程池注册表停机钩子：上下文关闭时对全部已注册池执行幂等 shutdown（观测+优雅停机收口）。
     *
     * <p>何时生效：{@code agentic.framework.async.enabled} 缺省或为 true，且上下文无自定义
     * ExecutorRegistryLifecycle bean。如何覆盖：业务侧自行声明同类型 @Bean 即可让位
     * （@ConditionalOnMissingBean 保护，参照 RedisAutoConfiguration 的缺省 bean 语义）。</p>
     */
    @Bean
    @ConditionalOnMissingBean
    public ExecutorRegistryLifecycle executorRegistryLifecycle() {
        return new ExecutorRegistryLifecycle();
    }
}
