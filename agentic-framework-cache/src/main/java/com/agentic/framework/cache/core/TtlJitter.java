package com.agentic.framework.cache.core;

import java.util.concurrent.ThreadLocalRandom;

/**
 * BB-4：缓存 TTL 随机化（雪崩防护）——批量同时写入的缓存加抖动，避免同批过期雪崩。
 * CK-E2：实例 bean 化（FrameworkCacheAutoConfiguration @Bean 注入 percent）。原静态
 * configure 隐藏注值面退役（BU-12/E2 禁 autoconfig 副作用）；同签名静/实方法不可共存，
 * 静态面全删，消费方同步实例化迁移（RedisResultCache 默认 20% 构造通道+ItineraryDetailCache
 * ObjectProvider 注入，两处迁移披露于各自类注）。
 */
public class TtlJitter {

    private final int jitterPercent;

    public TtlJitter(int jitterPercent) {
        this.jitterPercent = Math.max(0, jitterPercent);
    }

    /** 实例面：基准 TTL 加 [0, base*percent%] 抖动（恒正偏移）。 */
    public long jitter(long baseMillis) {
        if (baseMillis <= 0) {
            return baseMillis;
        }
        long amp = Math.max(1, baseMillis * jitterPercent / 100);
        return baseMillis + ThreadLocalRandom.current().nextLong(0, amp);
    }

    /** 实例面 Duration 重载（RedisResultCache/ItineraryDetailCache 主消费形态）。 */
    public java.time.Duration jitter(java.time.Duration base) {
        if (base == null || base.isZero() || base.isNegative()) {
            return base;
        }
        return java.time.Duration.ofMillis(jitter(base.toMillis()));
    }

}
