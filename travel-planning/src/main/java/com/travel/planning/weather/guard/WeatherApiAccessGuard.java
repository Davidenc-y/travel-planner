package com.travel.planning.weather.guard;

import com.agentic.framework.core.guard.CircuitBreaker;
import com.agentic.framework.core.guard.RequestThrottle;
import com.travel.planning.weather.WeatherProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDate;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * M15-1：Open-Meteo 统一外部调用守卫（与 MapApiAccessGuard 同构）：
 * Redis 日预算 3000 → ≤1 QPS 匀速 → 三态熔断 → 真实调用。
 * Redis 不可用 fail-closed；失败也计数（与外部预算语义一致）。
 */
@Slf4j
@Component
public class WeatherApiAccessGuard {

    private final StringRedisTemplate redisTemplate;
    private final WeatherProperties props;
    /** CE-E1：组合器迁移（组合顺序/熔断面由框架 ExternalApiGuard 承接；Redis 日预算逻辑
     * 经 QuotaGuard 端口保留在本类逐字不动——阈值/键名/日志语义逐字段对照） */
    private final com.agentic.framework.core.guard.ExternalApiGuard guard;

    public WeatherApiAccessGuard(StringRedisTemplate redisTemplate, WeatherProperties props) {
        this.redisTemplate = redisTemplate;
        this.props = props;
        int intervalMs = Math.max(1, 1000 / Math.max(1, props.getMaxQps()));
        this.guard = new com.agentic.framework.core.guard.ExternalApiGuard(
                this::tryAcquire,
                new RequestThrottle(intervalMs, 0, 0),
                new CircuitBreaker(
                        props.getCircuitFailureThreshold(),
                        props.getCircuitWindowMs(),
                        props.getCircuitOpenMs()),
                "WeatherApi");
    }

    public <T> Optional<T> execute(Supplier<Optional<T>> action) {
        return guard.execute(null, action);
    }

    private boolean tryAcquire(String apiTag) {
        String day = LocalDate.now().toString().replace("-", "");
        String key = "travel:weather:quota:" + day;
        try {
            Long used = redisTemplate.opsForValue().increment(key);
            if (used != null && used == 1L) {
                redisTemplate.expire(key, Duration.ofDays(2));
            }
            if (used == null || used > props.getDayQuota()) {
                if (used != null) {
                    redisTemplate.opsForValue().decrement(key);
                }
                log.warn("[WeatherApi] 日配额已用尽: {}/{}", used, props.getDayQuota());
                return false;
            }
            if (used >= props.getDayQuota() * 0.9) {
                log.warn("[WeatherApi] 已达 90% 日预算: {}/{}", used, props.getDayQuota());
            }
            return true;
        } catch (Exception e) {
            log.warn("[WeatherApi] Redis 计数失败，fail-closed: {}", e.getMessage());
            return false;
        }
    }
}
