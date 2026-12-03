package com.agentic.framework.lock.core;

import com.agentic.framework.lock.core.LockPort;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/**
 * X-7a：Redisson 分布式锁装配（{@code agentic.lock.redisson.enabled=false} 默认关=E-33 现状等价：
 * 两 Bean 均不装配，LockPort 注入落至 NoOpLockPort）。
 *
 * <p>r3 裁定：独立 {@code Redisson.create(config)} core 实例直连——禁 redisson-spring-boot-starter
 * 入模块（starter 会替换 Boot 的 Redis 连接工厂，被动回归 22 处 StringRedisTemplate 触点）；
 * config 读 {@code spring.data.redis.host/port}，认证值优先读取
 * {@code spring.data.redis.auth-param}，并以 Boot 标准 {@code spring.data.redis.password}
 * 兼容兜底；两者均空时不设置密码字段，避免发送空 AUTH。Sentinel、Cluster、TLS
 * 地址形态不在当前单机连接配置范围内，启用前须单独扩展。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "agentic.lock.redisson", name = "enabled", havingValue = "true")
public class RedissonLockConfig {

    @Bean(destroyMethod = "shutdown")
    @ConditionalOnMissingBean(name = "agenticRedissonClient")
    public RedissonClient agenticRedissonClient(
            @Value("${spring.data.redis.host:}") String host,
            @Value("${spring.data.redis.port:}") String portStr,
            @Value("${spring.data.redis.password:${spring.data.redis.auth-param:}}") String authParam) {
        if (host == null || host.isBlank() || portStr == null || portStr.isBlank()) {
            throw new IllegalStateException(
                    "agentic.lock.redisson.enabled=true 须显式配置 spring.data.redis.host/port");
        }
        int port;
        try {
            port = Integer.parseInt(portStr.trim());
        } catch (NumberFormatException e) {
            throw new IllegalStateException(
                    "agentic.lock.redisson.enabled=true 须显式配置合法整数 spring.data.redis.port: " + portStr, e);
        }
        return Redisson.create(buildConfig(host.trim(), port, authParam));
    }

    /** @Primary：启用时接管 LockPort 注入（NoOpLockPort 仍存在作兜底）。 */
    @Bean
    @Primary
    @ConditionalOnMissingBean(name = "redissonLockPort")
    public LockPort redissonLockPort(RedissonClient agenticRedissonClient,
                                     org.springframework.core.env.Environment environment) {
        return new RedissonLockPort(agenticRedissonClient, environment);
    }

    /** 包级可见供单测参数断言（纯 Config 构建，不连真实 Redis）。 */
    static Config buildConfig(String host, int port) {
        return buildConfig(host, port, "");
    }

    /** BV-9：非空 auth-param（或 password 兼容兜底）才写入认证字段。 */
    static Config buildConfig(String host, int port, String authParam) {
        Config config = new Config();
        var server = config.useSingleServer().setAddress("redis://" + host + ":" + port);
        if (authParam != null && !authParam.isBlank()) {
            server.setPassword(authParam);
        }
        return config;
    }
}
