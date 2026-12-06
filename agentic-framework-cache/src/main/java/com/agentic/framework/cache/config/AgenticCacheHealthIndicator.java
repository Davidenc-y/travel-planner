package com.agentic.framework.cache.config;

import com.agentic.framework.core.exec.HealthProbe;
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
    private final long probeTimeoutMs;

    public AgenticCacheHealthIndicator(ObjectProvider<StringRedisTemplate> templateProvider, long probeTimeoutMs) {
        this.templateProvider = templateProvider;
        this.probeTimeoutMs = probeTimeoutMs;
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
        // CX-H5：真探针限时——Redis 不可达时 ping 会阻塞到连接超时，拖垮 /actuator/health 的响应
        return HealthProbe.withTimeout(() -> ping(factory), probeTimeoutMs, "redis");
    }

    private Health ping(RedisConnectionFactory factory) {
        try (RedisConnection connection = factory.getConnection()) {
            String response = connection.ping();
            return Health.up().withDetail("response", response).build();
        } catch (Exception ex) {
            return Health.down(ex).build();
        }
    }
}
