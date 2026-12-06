package com.agentic.framework.cache.config;

import com.agentic.framework.cache.core.RedisResultCache;
import com.agentic.framework.cache.core.RedisKeyRegistry;
import com.agentic.framework.cache.core.TtlJitter;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 框架缓存装配（BE-1 壳，BG-1 实质化；装配风格参照
 * spring-boot-autoconfigure:RedisAutoConfiguration——E-70）。
 *
 * <p>容器面盘点（BF-1）：RedisKeyRegistry 纯静态工具/TtlJitter 实例 bean（CK-E2），RedisResultCache 为按前缀
 * {@code new} 构造的库类（消费方各自持有 travel:attr:/travel:cache: 等实例）——本模块核心库面
 * 仍无容器 bean；BG-1 起注册声明面（Properties 绑定+健康探针），强注册缓存单例依旧不引入
 * （每前缀多实例语义保持，功能不变红线）。</p>
 *
 * <p>类级条件由复合注解 {@link ConditionalOnAgenticCache} 统一承载（E-73）：类路径
 * StringRedisTemplate + {@code agentic.cache.enabled}（原 agentic.framework.cache 键自 BF-9
 * 引入以来全仓零引用，键面随 E-71 前缀方案统一为 agentic.cache，matchIfMissing 语义不变）。</p>
 */
@AutoConfiguration
@ConditionalOnAgenticCache
@EnableConfigurationProperties(AgenticCacheProperties.class)
public class FrameworkCacheAutoConfiguration {

    /** BW-12①：键目录合并视图（框架段 ENTRIES 原序+业务贡献段按 @Order 收集序）——
     *  AdminCacheController 单点消费；业务侧经 KeyCatalogContributor 贡献（E-110）。 */
    @org.springframework.context.annotation.Bean
    @ConditionalOnMissingBean
    public com.agentic.framework.cache.core.RedisKeyRegistry.KeyEntry[] redisKeyCatalogView(
            org.springframework.beans.factory.ObjectProvider<com.agentic.framework.cache.core.KeyCatalogContributor> contributors) {
        java.util.List<com.agentic.framework.cache.core.RedisKeyRegistry.KeyEntry> contributed = new java.util.ArrayList<>();
        contributors.orderedStream().forEach(c -> contributed.addAll(c.keyEntries()));
        return com.agentic.framework.cache.core.RedisKeyRegistry.mergedEntries(contributed);
    }

    /**
     * 健康探针嵌套装配：仅当 actuator 在类路径时注册（消费方无 actuator 不受累），
     * ping 探针只在 Redis ping 路径取数，不做键计数（方案 BG-1 修订）。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.boot.actuate.health.HealthIndicator")
    static class CacheHealthConfiguration {

        @Bean
        @ConditionalOnMissingBean
        @ConditionalOnClass(name = "org.springframework.boot.actuate.health.HealthIndicator")
        public AgenticCacheHealthIndicator agenticCacheHealthIndicator(ObjectProvider<StringRedisTemplate> templateProvider,
                                                                        ObjectProvider<com.agentic.framework.core.config.AgenticHealthProperties> healthProperties) {
            // CX-H5：探针超时取 agentic.health.probe-timeout-ms（属性 bean 缺席=框架缺省 1000ms）
            return new AgenticCacheHealthIndicator(templateProvider,
                    healthProperties.getIfAvailable(com.agentic.framework.core.config.AgenticHealthProperties::new).getProbeTimeoutMs());
        }
    }
    /** CK-E2：TtlJitter 实例 bean 化（原静态 configure 隐藏注值退役——E2 禁 autoconfig
     *  构造器隐藏注值静态面；消费方改注入实例。库风格静态注册表面豁免见 D4/E2 边界声明）。 */
    @Bean
    @ConditionalOnMissingBean
    public com.agentic.framework.cache.core.TtlJitter ttlJitter(
            com.agentic.framework.cache.config.AgenticCacheProperties properties) {
        return new com.agentic.framework.cache.core.TtlJitter(properties.getTtlJitterPercent());
    }

}
