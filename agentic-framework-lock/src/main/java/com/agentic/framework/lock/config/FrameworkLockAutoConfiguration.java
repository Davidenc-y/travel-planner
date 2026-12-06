package com.agentic.framework.lock.config;

import com.agentic.framework.lock.core.LockPort;
import com.agentic.framework.lock.core.NoOpLockPort;
import com.agentic.framework.lock.core.RedissonLockPort;
import com.agentic.framework.lock.core.RedisSetnxLockPort;
import com.agentic.framework.lock.core.AgenticLockAspect;
import com.agentic.framework.lock.core.RedissonLockConfig;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 框架锁装配（BE-2 壳，BF-2 实质化，BG-2 条件化；装配风格参照
 * spring-boot-autoconfigure:RedisAutoConfiguration——E-70 禁偏离自行设计）。
 *
 * <p>容器面：NoOpLockPort 常驻兜底；RedisSetnxLockPort 按 {@code agentic.lock.setnx.enabled}
 * 条件装配（@Primary 接管注入）；Redisson 通道经 @Import 接管 RedissonLockConfig——其自带
 * {@code agentic.lock.redisson.enabled} 条件原样生效；@AgenticLock 切面常驻（无 LockPort 时零拦截放行）。
 * 消费方扫描面扩展仅为 belt-and-braces 双通道保底，主通道=AutoConfiguration.imports。</p>
 *
 * <p>类级条件由复合注解 {@link ConditionalOnAgenticLock} 统一承载（E-73）：类路径
 * StringRedisTemplate + {@code agentic.lock.enabled}（原 agentic.framework.lock 键自 BF-9
 * 引入以来全仓零引用，键面随 E-71 前缀方案统一为 agentic.lock，matchIfMissing 语义不变）。
 * 既有 迁移期旧键族 旧键经 NamespaceBridge 桥接投影续命、零触碰（E-71/红线⑧）。</p>
 */
@AutoConfiguration
@ConditionalOnAgenticLock
@EnableConfigurationProperties(AgenticLockProperties.class)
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
     * <p>何时生效：{@code agentic.lock.setnx.enabled=true}（缺省 false=E-33 现状等价）且无自定义实现。
     * 如何覆盖：业务侧声明 RedisSetnxLockPort 类型 bean，或以 @Primary 声明其他 LockPort 实现。</p>
     */
    @Bean
    @Primary
    @ConditionalOnProperty(name = "agentic.lock.setnx.enabled", havingValue = "true")
    @ConditionalOnMissingBean(RedisSetnxLockPort.class)
    public RedisSetnxLockPort redisSetnxLockPort(StringRedisTemplate redis,
                                                 org.springframework.core.env.Environment environment) {
        return new RedisSetnxLockPort(redis, environment);
    }

    /**
     * @AgenticLock 注解拦截切面：SpEL 锁名渲染 + LockStrategy 三通道分派。
     *
     * <p>何时生效：始终装配（上下文无 LockPort bean 时零拦截放行=防御性分支）。
     * 如何覆盖：业务侧声明自己的 AgenticLockAspect 类型 bean 即可让位。</p>
     */
    @Bean
    @ConditionalOnMissingBean(AgenticLockAspect.class)
    public AgenticLockAspect agenticLockAspect(ObjectProvider<LockPort> lockPortProvider) {
        return new AgenticLockAspect(lockPortProvider);
    }

    /**
     * 健康探针嵌套装配：仅当 actuator 在类路径时注册（消费方无 actuator 不受累）；
     * LockPort ping=主适配器一次即获即释（BG-2；探针键经 AgenticLockProperties 可配）。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.boot.actuate.health.HealthIndicator")
    static class LockHealthConfiguration {

        @Bean
        @ConditionalOnMissingBean
        @ConditionalOnClass(name = "org.springframework.boot.actuate.health.HealthIndicator")
        public AgenticLockHealthIndicator agenticLockHealthIndicator(ObjectProvider<LockPort> lockPortProvider,
                                                                     AgenticLockProperties properties,
                                                                     ObjectProvider<com.agentic.framework.core.config.AgenticHealthProperties> healthProperties) {
            // CX-H5：探针超时取 agentic.health.probe-timeout-ms（属性 bean 缺席=框架缺省 1000ms）
            return new AgenticLockHealthIndicator(lockPortProvider, properties.getHealthProbeKey(),
                    healthProperties.getIfAvailable(com.agentic.framework.core.config.AgenticHealthProperties::new).getProbeTimeoutMs());
        }
    }
}
