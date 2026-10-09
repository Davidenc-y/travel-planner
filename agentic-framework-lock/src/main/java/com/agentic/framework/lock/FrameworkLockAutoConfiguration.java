package com.agentic.framework.lock;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 框架锁装配（BE-2 壳，BF-2 实质化；装配风格参照
 * spring-boot-autoconfigure:RedisAutoConfiguration——E-70 禁偏离自行设计）。
 *
 * <p>容器面：NoOpLockPort 常驻兜底；RedisSetnxLockPort 按 {@code travel.lock.setnx.enabled}
 * 条件装配（@Primary 接管注入）；Redisson 通道经 @Import 接管 RedissonLockConfig——其自带
 * {@code travel.lock.redisson.enabled} 条件原样生效；@TravelLock 切面常驻（无 LockPort 时零拦截放行）。
 * 消费方扫描面扩展仅为 belt-and-braces 双通道保底，主通道=AutoConfiguration.imports。</p>
 */
@AutoConfiguration
@ConditionalOnProperty(prefix = "agentic.framework.lock", name = "enabled", havingValue = "true", matchIfMissing = true)
@Import(RedissonLockConfig.class)
public class FrameworkLockAutoConfiguration {

    /**
     * 默认锁端口：进程内 synchronized 串行（单实例语义=现状等价，E-33 默认）。
     *
     * <p>何时生效：始终装配（无分布式环境的兜底实现；redisson/setnx 通道开启时被 @Primary 让位注入）。
     * 如何覆盖：业务侧声明自己的 NoOpLockPort 类型 bean 即可让位（@ConditionalOnMissingBean 保护）。</p>
     */
    @Bean
    @ConditionalOnMissingBean(NoOpLockPort.class)
    public NoOpLockPort noOpLockPort() {
        return new NoOpLockPort();
    }

    /**
     * SETNX 锁端口：value=实例标识防误删，不可重入（与 redisson 通道互斥声明，同开=双 @Primary 启动失败快速暴露）。
     *
     * <p>何时生效：{@code travel.lock.setnx.enabled=true}（缺省 false=E-33 现状等价）且无自定义实现。
     * 如何覆盖：业务侧声明 RedisSetnxLockPort 类型 bean，或以 @Primary 声明其他 LockPort 实现。</p>
     */
    @Bean
    @Primary
    @ConditionalOnProperty(name = "travel.lock.setnx.enabled", havingValue = "true")
    @ConditionalOnMissingBean(RedisSetnxLockPort.class)
    public RedisSetnxLockPort redisSetnxLockPort(StringRedisTemplate redis) {
        return new RedisSetnxLockPort(redis);
    }

    /**
     * @TravelLock 注解拦截切面：SpEL 锁名渲染 + LockStrategy 三通道分派。
     *
     * <p>何时生效：始终装配（上下文无 LockPort bean 时零拦截放行=防御性分支）。
     * 如何覆盖：业务侧声明自己的 TravelLockAspect 类型 bean 即可让位。</p>
     */
    @Bean
    @ConditionalOnMissingBean(TravelLockAspect.class)
    public TravelLockAspect travelLockAspect() {
        return new TravelLockAspect();
    }
}
