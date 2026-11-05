package com.agentic.framework.core.guard;

import lombok.extern.slf4j.Slf4j;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * 轻量三态熔断器（F91 自宿主业务侧下沉入框架，F110-B）。
 *
 * <p>CLOSED（正常）→ 计数窗口（windowMs）内失败计数达 failureThreshold → OPEN（熔断 openTimeoutMs）→ HALF_OPEN
 * （放行一个探测请求）→ 成功回 CLOSED / 失败回 OPEN。BW-6⑤ javadoc 定版：阈值按失败计数（非失败率），计数随窗口滚动重置（windowStart 超 windowMs 后归零重计）——与 onFailure 实现一致。线程安全、无外部依赖，
 * 供 planning/knowledge/crawl 复用；接口可替换为 resilience4j 实现。</p>
 */
@Slf4j
public class CircuitBreaker {

    public enum State { CLOSED, OPEN, HALF_OPEN }

    private final int failureThreshold;
    private final long windowMs;
    private final long openTimeoutMs;

    private final AtomicReference<State> state = new AtomicReference<>(State.CLOSED);
    private final AtomicInteger failures = new AtomicInteger();
    private final AtomicLong windowStart = new AtomicLong(System.currentTimeMillis());
    private final AtomicLong openedAt = new AtomicLong(0);
    /** M3-8：HALF_OPEN 单探测许可（防并发全部放行） */
    private final AtomicBoolean halfOpenProbe = new AtomicBoolean(false);

    public CircuitBreaker(int failureThreshold, long windowMs, long openTimeoutMs) {
        this.failureThreshold = Math.max(1, failureThreshold);
        this.windowMs = Math.max(1000, windowMs);
        this.openTimeoutMs = Math.max(1000, openTimeoutMs);
    }

    /**
     * 在熔断保护下执行 supplier。
     *
     * @return 成功返回结果；失败抛 {@link CircuitOpenException}（调用方降级）
     */
    public <T> T call(String key, Supplier<T> supplier) {
        if (isOpen()) {
            throw new CircuitOpenException("熔断中: " + key);
        }
        boolean probe = state.get() == State.HALF_OPEN;
        if (probe && !halfOpenProbe.compareAndSet(false, true)) {
            throw new CircuitOpenException("半开探测中，拒绝并发请求: " + key);
        }
        try {
            T result = supplier.get();
            onSuccess();
            return result;
        } catch (Exception e) {
            onFailure();
            throw e;
        } finally {
            if (probe) {
                halfOpenProbe.set(false);
            }
        }
    }

    /** CL-A1：带失败谓词的调用保护（predicate 返回 false 的异常不计次——调用方条件性拒绝≠被保护目标故障）。 */
    public <T> T call(String key, Supplier<T> supplier, Predicate<Throwable> countFailure) {
        if (isOpen()) {
            throw new CircuitOpenException("熔断中: " + key);
        }
        boolean probe = state.get() == State.HALF_OPEN;
        if (probe && !halfOpenProbe.compareAndSet(false, true)) {
            throw new CircuitOpenException("半开探测中，拒绝并发请求: " + key);
        }
        try {
            T result = supplier.get();
            onSuccess();
            return result;
        } catch (Exception e) {
            if (countFailure == null || countFailure.test(e)) {
                onFailure();
            }
            throw e;
        } finally {
            if (probe) {
                halfOpenProbe.set(false);
            }
        }
    }

    public State state() {
        return state.get();
    }

    /** M10-2c：公开 OPEN 判定（内部自动完成 OPEN→HALF_OPEN 超时迁移）。 */
    public boolean isOpen() {
        if (state.get() == State.OPEN) {
            if (System.currentTimeMillis() - openedAt.get() >= openTimeoutMs) {
                if (state.compareAndSet(State.OPEN, State.HALF_OPEN)) {
                    log.warn("[CircuitBreaker] 进入半开探测: 允许单个请求");
                }
            }
            return state.get() == State.OPEN;
        }
        return false;
    }

    /** M10-2c：成功记录（CLOSED 复位 / HALF_OPEN 探测成功回 CLOSED）。 */
    public void recordSuccess() {
        onSuccess();
    }

    /** M10-2c：失败记录（CLOSED/HALF_OPEN 计数，超阈值 OPEN）。 */
    public void recordFailure() {
        onFailure();
    }

    /** M10-2c：半开探测许可（同一时刻仅一个探测请求）。 */
    public boolean tryAcquireProbe() {
        return halfOpenProbe.compareAndSet(false, true);
    }

    /** M10-2c：释放半开探测许可。 */
    public void releaseProbe() {
        halfOpenProbe.set(false);
    }

    private void onSuccess() {
        if (state.get() == State.HALF_OPEN) {
            state.set(State.CLOSED);
            failures.set(0);
            log.info("[CircuitBreaker] 探测成功，恢复 CLOSED");
        } else {
            failures.set(0);
        }
    }

    private void onFailure() {
        long now = System.currentTimeMillis();
        if (now - windowStart.get() > windowMs) {
            windowStart.set(now);
            failures.set(0);
        }
        if (failures.incrementAndGet() >= failureThreshold) {
            if (state.compareAndSet(State.CLOSED, State.OPEN)
                    || state.compareAndSet(State.HALF_OPEN, State.OPEN)) {
                openedAt.set(System.currentTimeMillis());
                log.warn("[CircuitBreaker] 触发熔断 OPEN: 连续失败={}", failures.get());
            }
        }
    }

    /** 熔断异常（调用方据此降级） */
    public static class CircuitOpenException extends RuntimeException {
        public CircuitOpenException(String message) {
            super(message);
        }
    }

    /** 按 key 管理多实例的注册表 */
    public static class Registry {
        private final ConcurrentMap<String, CircuitBreaker> breakers = new ConcurrentHashMap<>();
        private final int failureThreshold;
        private final long windowMs;
        private final long openTimeoutMs;

        public Registry(int failureThreshold, long windowMs, long openTimeoutMs) {
            this.failureThreshold = failureThreshold;
            this.windowMs = windowMs;
            this.openTimeoutMs = openTimeoutMs;
        }

        public CircuitBreaker of(String key) {
            return breakers.computeIfAbsent(key,
                    k -> new CircuitBreaker(failureThreshold, windowMs, openTimeoutMs));
        }
    }
}
