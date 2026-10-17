package com.agentic.framework.cache.core;

import java.util.concurrent.ThreadLocalRandom;

/**
 * BB-4：缓存 TTL 随机化工具（雪崩防护）——批量同时写入的缓存加 ±20% 抖动，
 * 避免同批过期引发雪崩式击穿。纯静态工具零依赖。
 */
public final class TtlJitter {

    private TtlJitter() {
    }

    /** BU-12 收尾：抖动百分比接线（Properties.ttlJitterPercent 装配期注入；缺省 20=原常量等价）。 */
    private static volatile int jitterPercent = 20;

    /** AutoConfiguration 装配期单点注入（AgenticCacheProperties.ttlJitterPercent）。 */
    public static void configure(int percent) {
        jitterPercent = Math.max(0, percent);
    }

    /** 在基准 TTL 上加 [0, base*jitterPercent%] 的随机抖动（恒正偏移——只增不减，不缩短有效窗口）。 */
    public static long jitter(long baseMillis) {
        if (baseMillis <= 0) {
            return baseMillis;
        }
        long amp = Math.max(1, baseMillis * jitterPercent / 100);
        return baseMillis + ThreadLocalRandom.current().nextLong(0, amp);
    }

    /** Duration 版。 */
    public static java.time.Duration jitter(java.time.Duration base) {
        return java.time.Duration.ofMillis(jitter(base.toMillis()));
    }
}
