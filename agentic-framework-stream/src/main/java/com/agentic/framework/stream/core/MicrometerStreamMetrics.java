package com.agentic.framework.stream.core;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import java.time.Duration;

/**
 * CW-H4：框架缺省流式指标实现（Micrometer；指标名前缀 {@code agentic.stream.*}；
 * 业务侧可提供自定义 {@link StreamMetrics} bean 覆盖）。
 */
public class MicrometerStreamMetrics implements StreamMetrics {

    private final MeterRegistry registry;

    public MicrometerStreamMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    @Override
    public void started(String domain) {
        Counter.builder("agentic.stream.started")
                .tag("domain", domain == null ? "default" : domain)
                .register(registry)
                .increment();
    }

    @Override
    public void completed(String domain, long elapsedMs) {
        String d = domain == null ? "default" : domain;
        Counter.builder("agentic.stream.completed")
                .tag("domain", d)
                .register(registry)
                .increment();
        Timer.builder("agentic.stream.duration")
                .tag("domain", d)
                .register(registry)
                .record(Duration.ofMillis(Math.max(0L, elapsedMs)));
    }

    @Override
    public void failed(String domain, Throwable error, long elapsedMs) {
        Counter.builder("agentic.stream.failed")
                .tag("domain", domain == null ? "default" : domain)
                .tag("error", error == null ? "unknown" : error.getClass().getSimpleName())
                .register(registry)
                .increment();
    }
}
