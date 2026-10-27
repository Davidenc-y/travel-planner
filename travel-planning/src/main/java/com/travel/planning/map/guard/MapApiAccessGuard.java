package com.travel.planning.map.guard;

import com.agentic.framework.core.guard.CircuitBreaker;
import com.agentic.framework.core.guard.RequestThrottle;
import com.travel.planning.map.amap.AmapMapProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * 高德外部调用统一入口（M12-2）：配额 → 限频 → 熔断 → 真实调用。
 *
 * <p>语义：配额不足/熔断/异常一律返回 Optional.empty()（上层降级）；
 * 配额只在真实网络调用前扣减一次，失败也计数（与爬虫预算语义一致）。</p>
 */
@Slf4j
@Component
public class MapApiAccessGuard {

    private final MapQuotaGuardService quotaService;
    /** CE-E1：组合器迁移（throttle/熔断面由框架 ExternalApiGuard 承接；per-api-key 配额
     * 经 QuotaGuard 端口保留 MapQuotaGuardService 不动；attempts 计数面保留本类） */
    private final com.agentic.framework.core.guard.ExternalApiGuard guard;
    private final ConcurrentMap<String, AtomicInteger> attempts = new ConcurrentHashMap<>();

    public MapApiAccessGuard(MapQuotaGuardService quotaService, AmapMapProperties props) {
        this.quotaService = quotaService;
        int intervalMs = Math.max(1, 1000 / Math.max(1, props.getMaxQps()));
        this.guard = new com.agentic.framework.core.guard.ExternalApiGuard(
                quotaService::tryAcquire,
                new RequestThrottle(intervalMs, 0, 0),
                new CircuitBreaker(
                        props.getCircuitFailureThreshold(),
                        props.getCircuitWindowMs(),
                        props.getCircuitOpenMs()),
                "MapApiAccess");
    }

    public <T> Optional<T> execute(String api, Supplier<Optional<T>> action) {
        return guard.execute(api, () -> {
            attempts.computeIfAbsent(api, k -> new AtomicInteger()).incrementAndGet();
            return action.get();
        });
    }

    /** 自启动以来的真实网络调用次数（api=route/geocode）。 */
    public int attemptsOf(String api) {
        AtomicInteger counter = attempts.get(api);
        return counter == null ? 0 : counter.get();
    }
}
