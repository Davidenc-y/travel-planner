package com.agentic.framework.cache.config;

import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;

/**
 * 框架缓存健康指示器（BG-1）：Redis PING 探针。
 *
 * <p>修订约束（方案 BG-1）：只做 ping 不做键计数——SCAN 在健康检查路径过重，
 * 防 /actuator/health 响应劣化。无 StringRedisTemplate bean 时报 unknown（框架库
 * 面向任意消费者，缺 Redis 容器属合法形态，不算 DOWN）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public class AgenticCacheHealthIndicator implements HealthIndicator {

    private final ObjectProvider<StringRedisTemplate> templateProvider;

    public AgenticCacheHealthIndicator(ObjectProvider<StringRedisTemplate> templateProvider) {
        this.templateProvider = templateProvider;
    }

    @Override
    public Health health() {
        StringRedisTemplate template = templateProvider.getIfAvailable();
        if (template == null) {
            return Health.unknown().withDetail("reason", "no StringRedisTemplate bean in context").build();
        }
        RedisConnectionFactory factory = template.getConnectionFactory();
        if (factory == null) {
            return Health.unknown().withDetail("reason", "no RedisConnectionFactory on template").build();
        }
        try (RedisConnection connection = factory.getConnection()) {
            String response = connection.ping();
            return Health.up().withDetail("response", response).build();
        } catch (Exception ex) {
            return Health.down(ex).build();
        }
    }
}
