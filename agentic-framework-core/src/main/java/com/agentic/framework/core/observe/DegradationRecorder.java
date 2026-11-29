package com.agentic.framework.core.observe;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * CV-H8a④：静默降级计数器（Micrometer agentic.degraded.total{reason}；
 * 无 MeterRegistry 时 no-op——零 Micrometer 宿主安全面）。
 *
 * <p>接入面：8 个用户可感降级点（knowledge 空结果/全低置信、Feign 失败、
 * rerank fail-open、bm25-only、扩展回退单变体、模型回退、图流失败转阻塞重跑、
 * 直答兜底文案）。各接入点以 {@code record("reason")} 一行接入。</p>
 */
public class DegradationRecorder {

    private final MeterRegistry registry;

    /** CV-H8a 切片 2：静态共享实例（观测横切面=静态共享（缺省 no-op）；框架 core 自动装配 install；业务类零构造参数变化）。 */
    private static volatile DegradationRecorder shared = new DegradationRecorder();

    private final java.util.concurrent.ConcurrentHashMap<String, Counter> counters = new java.util.concurrent.ConcurrentHashMap<>();

    public DegradationRecorder(MeterRegistry registry) {
        this.registry = registry;
    }

    /** 无 MeterRegistry 宿主构造=no-op 面。 */
    public DegradationRecorder() {
        this(null);
    }

    public static DegradationRecorder shared() {
        return shared;
    }

    public static void install(DegradationRecorder r) {
        shared = r != null ? r : new DegradationRecorder();
    }

    public void uninstall() {
        if (shared == this) {
            shared = new DegradationRecorder();
        }
    }

    /** 降级计数（reason=降级原因标签；无 registry=no-op；按 reason 缓存 Counter）。 */
    public void record(String reason) {
        if (registry != null && reason != null && !reason.isBlank()) {
            counters.computeIfAbsent(reason, r ->
                    Counter.builder("agentic.degraded.total")
                            .tag("reason", r)
                            .register(registry)
            ).increment();
        }
    }
}
