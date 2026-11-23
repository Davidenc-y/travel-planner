package com.agentic.framework.lock.core;

import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.UUID;
import java.util.function.Supplier;

import org.springframework.core.env.Environment;

/**
 * BD-1：SETNX 锁实现（value=实例标识防误删；不可重入；lease<=0 时 30s 兜底租期）。
 *
 * <p>修订 2026-10-06 四问复审：装配原=@Component+@Primary+@ConditionalOnProperty；BF-2 起三注解
 * 随 @Bean 方法迁移至 {@link FrameworkLockAutoConfiguration#redisSetnxLockPort(StringRedisTemplate)}
 * （类级条件注解对 @Bean 注册无效，必须同单元随迁防装配真空），NoOpLockPort 永远兜底；
 * {@code agentic.lock.setnx.enabled} 缺省 false=E-33 现状等价，与 redisson 开关文档声明互斥
 * （同开=双 @Primary 启动失败快速暴露）。无 Redisson 依赖的场景（knowledge/gateway）与
 * @AgenticLock 配套使用。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public class RedisSetnxLockPort implements LockPort {

    private final StringRedisTemplate redis;
    private final String prefix;

    /** BM-1a（E-100 收口）：setnx 锁键前缀 ns 派生（ns 派生拼接；缺省 ns 字节等价性凭证由 Nacos 快照与 NamespaceBridge 退役规程承载）。 */
    public RedisSetnxLockPort(StringRedisTemplate redis, Environment environment) {
        this.redis = redis;
        this.prefix = com.agentic.framework.core.AgenticNamespace.resolve(environment) + ":lock:setnx:";
    }

    @Override
    public <T> T trySupply(String key, long waitSec, long leaseSec, boolean proceedOnFailure, Supplier<T> action) {
        String k = prefix + key;
        String token = UUID.randomUUID().toString();
        if (!acquire(k, token, waitSec, leaseSec)) {
            if (proceedOnFailure) {
                return action.get();
            }
            // BL-4：用户文案外提 GlobalExceptionHandler（业务侧），框架仅持协议 code
            throw new LockFailureException(40901);
        }
        try {
            return action.get();
        } finally {
            unlockIfOwner(k, token);
        }
    }

    @Override
    public <T> T executeWithLock(String key, Supplier<T> action) {
        return trySupply(key, 0, -1, true, action);
    }

    /** BD-audit1（P0-③）：SKIP 第三通道——未获锁不执行返回 null（复用同一获取循环）。 */
    @Override
    public <T> T trySupplyOrSkip(String key, long waitSec, long leaseSec, Supplier<T> action) {
        String k = prefix + key;
        String token = UUID.randomUUID().toString();
        if (!acquire(k, token, waitSec, leaseSec)) {
            return null;
        }
        try {
            return action.get();
        } finally {
            unlockIfOwner(k, token);
        }
    }

    /** BW-6①：解锁单 Lua——GET→比对→DELETE 原子化（原三步非原子窗口内可误删他人新锁；错值不删）。 */
    private static final org.springframework.data.redis.core.script.DefaultRedisScript<Long> UNLOCK_SCRIPT =
            new org.springframework.data.redis.core.script.DefaultRedisScript<>(
                    "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) "
                            + "else return 0 end", Long.class);

    /** BW-6①：acquire 循环抽取（原 trySupply/trySupplyOrSkip 两段复制合一，语义逐字等价）。 */
    private boolean acquire(String k, String token, long waitSec, long leaseSec) {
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
        return Boolean.TRUE.equals(locked);
    }

    /** BW-6①：token 属主才删（Lua 原子；错值=锁已被他人持有/已过期，不删）。 */
    private void unlockIfOwner(String k, String token) {
        redis.execute(UNLOCK_SCRIPT, java.util.List.of(k), token);
    }
}

