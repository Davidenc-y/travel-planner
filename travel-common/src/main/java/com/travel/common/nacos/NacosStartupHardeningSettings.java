package com.travel.common.nacos;

import org.springframework.boot.context.properties.bind.Binder;

import java.time.Duration;

/**
 * Nacos 启动加固的开关与预算（2026-12-10 实弹判例）。
 *
 * <p>判例：IDE 启动 KnowledgeApplication 时 Nacos 登录读超时（nacos-client 3.0.3 的登录读超时
 * 硬编码 3000ms，且无重试），客户端无 token → 配置查询 403 user not found →
 * {@code optional:nacos:} 导入被静默跳过 → 服务以本地缺省值启动（Nacos 下发的
 * {@code web-search.enabled=false} 等全部失效）。触发条件是中间件 VM 的瞬时慢响应
 * （2 核 16 容器，负载 13~24），并非凭证或 VM 配置错误。</p>
 *
 * <p>取值时机在 config data 阶段——Nacos 配置本身尚未加载，取值只能来自 OS env / 系统属性 /
 * 已装载的本地 yml，所以经 {@link Binder} 手工绑定而非 {@code @ConfigurationProperties} bean。</p>
 *
 * <p>键面（additional-spring-configuration-metadata.json 在案）：
 * {@code travel.nacos.startup-hardening.enabled}（缺省 true）、
 * {@code travel.nacos.startup-hardening.max-wait}（缺省 60s，就绪探测与读取重试共用一份总预算）。
 * 判据阈值不外露为配置（改它们等于改判例的含义），仅留包级构造供测试缩短等待。</p>
 */
public final class NacosStartupHardeningSettings {

    public static final String ENABLED_KEY = "travel.nacos.startup-hardening.enabled";
    public static final String MAX_WAIT_KEY = "travel.nacos.startup-hardening.max-wait";

    /** 缺省总预算：判例里 Nacos 的慢响应持续约 20~50s。 */
    static final Duration DEFAULT_MAX_WAIT = Duration.ofSeconds(60);
    /** 判据：一次客户端同款登录（v3→404→v1）在此耗时内=服务端此刻不缺 CPU（实测 p50≈260ms / p99≈970ms）。 */
    static final Duration FAST_LOGIN_THRESHOLD = Duration.ofMillis(1500);
    /** 判据：就绪探测（无 bcrypt）在此耗时内才值得做登录探测。 */
    static final Duration FAST_READINESS_THRESHOLD = Duration.ofMillis(500);
    /** 读取失败后的重试间隔：客户端后台重登录节拍=5s，间隔须覆盖一个节拍才有意义。 */
    static final Duration RETRY_DELAY = Duration.ofSeconds(5);
    /** 就绪探测未通过时的再探间隔。 */
    static final Duration PROBE_DELAY = Duration.ofSeconds(2);

    private final boolean enabled;
    private final Duration maxWait;
    private final Duration fastLoginThreshold;
    private final Duration fastReadinessThreshold;
    private final Duration retryDelay;
    private final Duration probeDelay;

    public NacosStartupHardeningSettings(boolean enabled, Duration maxWait) {
        this(enabled, maxWait, FAST_LOGIN_THRESHOLD, FAST_READINESS_THRESHOLD, RETRY_DELAY, PROBE_DELAY);
    }

    /** 测试用：可缩短判据阈值与等待间隔。 */
    NacosStartupHardeningSettings(boolean enabled, Duration maxWait, Duration fastLoginThreshold,
            Duration fastReadinessThreshold, Duration retryDelay, Duration probeDelay) {
        this.enabled = enabled;
        this.maxWait = nonNegative(maxWait);
        this.fastLoginThreshold = nonNegative(fastLoginThreshold);
        this.fastReadinessThreshold = nonNegative(fastReadinessThreshold);
        this.retryDelay = nonNegative(retryDelay);
        this.probeDelay = nonNegative(probeDelay);
    }

    public static NacosStartupHardeningSettings from(Binder binder) {
        if (binder == null) {
            return new NacosStartupHardeningSettings(true, DEFAULT_MAX_WAIT);
        }
        boolean enabled = binder.bind(ENABLED_KEY, Boolean.class).orElse(true);
        Duration maxWait = binder.bind(MAX_WAIT_KEY, Duration.class).orElse(DEFAULT_MAX_WAIT);
        return new NacosStartupHardeningSettings(enabled, maxWait);
    }

    private static Duration nonNegative(Duration value) {
        return value == null || value.isNegative() ? Duration.ZERO : value;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public Duration maxWait() {
        return maxWait;
    }

    Duration fastLoginThreshold() {
        return fastLoginThreshold;
    }

    Duration fastReadinessThreshold() {
        return fastReadinessThreshold;
    }

    Duration retryDelay() {
        return retryDelay;
    }

    Duration probeDelay() {
        return probeDelay;
    }
}
