package com.agentic.framework.stream.config;

import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;

/**
 * 框架流式健康指示器（BG-2）：SSE 传输参数状态面。
 *
 * <p>修订约束记录：方案 BG-2 原案「SSE 适配器状态」若注入 SseStreamAdapter/TurnCancellationRegistry
 * 等扫描 bean，会违反 BE-5b knowledge 上下文选择性装配硬约束（knowledge 禁 service 子包，
 * AutoConfig 强注=启动失败）。故本探针取零依赖形态：校验 AgenticStreamProperties 传输参数自洽性
 * （timeout &gt; keepalive 才有意义）并回显当前生效值——配置态健康而非运行态 IO。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public class AgenticStreamHealthIndicator implements HealthIndicator {

    private final AgenticStreamProperties properties;

    public AgenticStreamHealthIndicator(AgenticStreamProperties properties) {
        this.properties = properties;
    }

    @Override
    public Health health() {
        if (properties.getTimeoutMs() <= properties.getKeepaliveMs()) {
            return Health.down()
                    .withDetail("reason", "stream timeoutMs must exceed keepaliveMs")
                    .withDetail("timeoutMs", properties.getTimeoutMs())
                    .withDetail("keepaliveMs", properties.getKeepaliveMs())
                    .build();
        }
        return Health.up()
                .withDetail("timeoutMs", properties.getTimeoutMs())
                .withDetail("keepaliveMs", properties.getKeepaliveMs())
                .withDetail("chunkMaxChars", properties.getChunkMaxChars())
                .build();
    }
}
