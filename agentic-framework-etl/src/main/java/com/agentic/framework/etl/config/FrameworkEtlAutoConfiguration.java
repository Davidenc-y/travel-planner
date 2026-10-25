package com.agentic.framework.etl.config;

import com.agentic.framework.etl.core.EtlChannel;
import com.agentic.framework.etl.core.ChangeBatch;
import com.agentic.framework.etl.core.ChannelResult;
import com.agentic.framework.etl.core.CacheInvalidationContract;
import com.agentic.framework.etl.core.StreamConsumerSkeleton;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 框架 ETL 装配（BE-8 壳，BF-9 实质化，BG-4a 条件化；E-68/E-70）。
 *
 * <p>Properties 通道：原 EtlChangeScanProperties（{@code travel.etl.change-scan.*} 既有键绑定）
 * 注册迁至本类 @EnableConfigurationProperties（原 @Component 走 knowledge 扫描退役）；
 * BO-2b（E-103②）：业务消费方 EtlChangeScanService 已迁 AgenticEtlProperties（R6 异名对
 * 经桥接三精确规则等价），legacy 注册撤除（零注入+注册点单化双核验）。
 * <b>BS-7 实锚定版</b>：本类=活装配家（@EnableConfigurationProperties(AgenticEtlProperties)
 * +健康探针 @Bean）——早前"类本体 @Deprecated 待删除"叙述系 BO-2b 迁移中间态遗留、
 * 与现状不符（曾误导独立审计死注册判读，R1 判例复刻：读注释推代码），已订正。
 * EtlChannel SPI 实现按方案留业务侧（BF-7a 已挂接 ReindexEtlChannel/
 * CacheInvalidateEtlChannel 双通道），本模块无上下文无关的可注册 bean。</p>
 *
 * <p>类级条件由复合注解 {@link ConditionalOnAgenticEtl} 统一承载（E-73）：类路径
 * MyBatis-Plus 注解 + {@code agentic.etl.enabled}（原 agentic.framework.etl 键自 BF-9
 * 引入以来全仓零引用，键面随 E-71 前缀方案统一为 agentic.etl，matchIfMissing 语义不变）。</p>
 */
@AutoConfiguration
@ConditionalOnAgenticEtl
// gate-B 冒烟修复（R12 判例第 3 例）：@ConditionalOnBean(StringRedisTemplate) 为顺序敏感条件——
// 不声明 After 时本装配先于 RedisAutoConfiguration 评估=条件假=骨架 bean 跳过=双服务 boot 断。
@AutoConfigureAfter(RedisAutoConfiguration.class)
@EnableConfigurationProperties(AgenticEtlProperties.class) // BO-2b: legacy EtlChangeScanProperties 注册撤除（E-103② 注册点单化）
public class FrameworkEtlAutoConfiguration {

    /**
     * 健康探针嵌套装配：仅当 actuator 在类路径时注册；扫描通道参数状态面零依赖
     * （BG-4b，通道执行体滞留业务侧——论证见 AgenticEtlHealthIndicator）。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.boot.actuate.health.HealthIndicator")
    static class EtlHealthConfiguration {

        @Bean
        @ConditionalOnMissingBean
        @ConditionalOnClass(name = "org.springframework.boot.actuate.health.HealthIndicator")
        public AgenticEtlHealthIndicator agenticEtlHealthIndicator(AgenticEtlProperties properties) {
            return new AgenticEtlHealthIndicator(properties);
        }
    }

    /**
     * CC-3a：Stream 消费骨架嵌套装配——仅当宿主带 StringRedisTemplate 时注册
     * （框架编排件无状态，键/组/消费者名/委托全部宿主传入；@ConditionalOnMissingBean
     * 先例=上方健康探针面；依赖 optional=true 零强制足迹）。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(StringRedisTemplate.class)
    static class StreamConsumerConfiguration {

        @Bean
        @ConditionalOnMissingBean
        @ConditionalOnBean(StringRedisTemplate.class)
        public StreamConsumerSkeleton streamConsumerSkeleton(StringRedisTemplate redisTemplate) {
            return new StreamConsumerSkeleton(redisTemplate.opsForStream());
        }
    }
}
