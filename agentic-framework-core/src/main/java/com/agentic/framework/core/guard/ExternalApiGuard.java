package com.agentic.framework.core.guard;

import lombok.extern.slf4j.Slf4j;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * CE-E1：External API guard 组合器——预算（{@link QuotaGuard} 端口）→ RequestThrottle 匀速
 * → CircuitBreaker 熔断 → 调用模板。
 *
 * <p>R2-6 定稿：预算经 QuotaGuard 端口——宿主各业务模块的 Redis/内存预算实现保留在模块内，
 * 接口统一由本框架提供（F110-B 预留位）；框架零存储零业务词表。多键位形态（per-api-key
 * 预算）按"每键一实例"装配保持行为等价。失败姿态（fail-open/closed）由 QuotaGuard 实现
 * 与宿主 action 自持；组合器对预算拒绝/熔断开启/调用异常统一返回 {@link Optional#empty()}。</p>
 */
@Slf4j
public class ExternalApiGuard {

    /** 预算端口：true=预算内放行；apiTag 供 per-key 实现取键（单键实现可忽略）。 */
    public interface QuotaGuard {
        boolean tryAcquire(String apiTag);
    }

    private final QuotaGuard quota;
    private final RequestThrottle throttle;
    private final CircuitBreaker breaker;
    private final String logTag;

    public ExternalApiGuard(QuotaGuard quota, RequestThrottle throttle, CircuitBreaker breaker,
            String logTag) {
        this.quota = quota;
        this.throttle = throttle;
        this.breaker = breaker;
        this.logTag = logTag;
    }

    /**
     * 组合顺序：quota → throttle → breaker（open 跳过 / HALF_OPEN 单探针）→ action。
     * apiTag 可空（单键守卫传 null=日志无键前缀段）；任何拒绝/异常返回 {@link Optional#empty()}
     * （降级面由宿主 action 的返回语义决定）。
     */
    public <T> Optional<T> execute(String apiTag, Supplier<Optional<T>> action) {
        String prefix = apiTag == null ? "" : apiTag + " ";
        if (!quota.tryAcquire(apiTag)) {
            return Optional.empty();
        }
        throttle.waitIfNeeded();
        if (breaker.isOpen()) {
            log.warn("[{}] {}熔断中，跳过真实调用", logTag, prefix);
            return Optional.empty();
        }
        boolean probe = breaker.state() == CircuitBreaker.State.HALF_OPEN;
        if (probe && !breaker.tryAcquireProbe()) {
            return Optional.empty();
        }
        try {
            Optional<T> result = action.get();
            breaker.recordSuccess();
            return result;
        } catch (Exception e) {
            breaker.recordFailure();
            log.warn("[{}] {}调用异常: {}", logTag, prefix, e.getMessage());
            return Optional.empty();
        } finally {
            if (probe) {
                breaker.releaseProbe();
            }
        }
    }
}
