package com.travel.common.lock;

import com.travel.common.exception.BusinessException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * BD-1：SETNX 锁实现（value=实例标识防误删；不可重入；lease<=0 时 30s 兜底租期）。
 *
 * <p>修订 2026-10-06 四问复审：装配=@Component+@Primary+@ConditionalOnProperty（与 RedissonLockConfig
 * 接管模式同构，NoOpLockPort 永远兜底）；{@code travel.lock.setnx.enabled} 缺省 false=E-33 现状等价，
 * 与 redisson 开关文档声明互斥（同开=双 @Primary 启动失败快速暴露）。无 Redisson 依赖的场景
 * （knowledge/gateway）与 @TravelLock 配套使用。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Component
@Primary
@ConditionalOnProperty(name = "travel.lock.setnx.enabled", havingValue = "true")
public class RedisSetnxLockPort implements LockPort {

    static final String KEY_PREFIX = "travel:lock:setnx:";

    private final StringRedisTemplate redis;

    public RedisSetnxLockPort(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public <T> T trySupply(String key, long waitSec, long leaseSec, boolean proceedOnFailure, Supplier<T> action) {
        String k = KEY_PREFIX + key;
        String token = UUID.randomUUID().toString();
        long leaseMs = leaseSec > 0 ? leaseSec * 1000 : 30_000;
        long deadline = System.currentTimeMillis() + waitSec * 1000;
        Boolean locked = redis.opsForValue().setIfAbsent(k, token, Duration.ofMillis(leaseMs));
        while (!Boolean.TRUE.equals(locked) && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            locked = redis.opsForValue().setIfAbsent(k, token, Duration.ofMillis(leaseMs));
        }
        if (!Boolean.TRUE.equals(locked)) {
            if (proceedOnFailure) {
                return action.get();
            }
            throw new BusinessException(40901, "操作频繁，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            // Lua 语义简化：token 相等才删（防超时后误删他人锁）
            String v = redis.opsForValue().get(k);
            if (token.equals(v)) {
                redis.delete(k);
            }
        }
    }

    @Override
    public <T> T executeWithLock(String key, Supplier<T> action) {
        return trySupply(key, 0, -1, true, action);
    }

    /** BD-audit1（P0-③）：SKIP 第三通道——未获锁不执行返回 null（复用同一获取循环）。 */
    @Override
    public <T> T trySupplyOrSkip(String key, long waitSec, long leaseSec, Supplier<T> action) {
        String k = KEY_PREFIX + key;
        String token = UUID.randomUUID().toString();
        long leaseMs = leaseSec > 0 ? leaseSec * 1000 : 30_000;
        long deadline = System.currentTimeMillis() + waitSec * 1000;
        Boolean locked = redis.opsForValue().setIfAbsent(k, token, Duration.ofMillis(leaseMs));
        while (!Boolean.TRUE.equals(locked) && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            locked = redis.opsForValue().setIfAbsent(k, token, Duration.ofMillis(leaseMs));
        }
        if (!Boolean.TRUE.equals(locked)) {
            return null;
        }
        try {
            return action.get();
        } finally {
            String v = redis.opsForValue().get(k);
            if (token.equals(v)) {
                redis.delete(k);
            }
        }
    }
}
