package com.agentic.framework.memory.config;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;

/**
 * 框架记忆健康指示器（BG-4b 建；BK-4b 探测目标随会话域迁移调整）。
 *
 * <p>原探测=SessionStorePort ping（只读存在性查询，端口迁 travel-memory 后归业务侧
 * 健康面）；现探测=AgenticMemoryProperties 装配存在性（框架记忆装配面存活语义），
 * 上下文无装配 bean 时报 unknown（形态沿用）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public class AgenticMemoryHealthIndicator implements HealthIndicator {

    private final ObjectProvider<AgenticMemoryProperties> memoryPropertiesProvider;

    public AgenticMemoryHealthIndicator(ObjectProvider<AgenticMemoryProperties> memoryPropertiesProvider) {
        this.memoryPropertiesProvider = memoryPropertiesProvider;
    }

    @Override
    public Health health() {
        AgenticMemoryProperties props = memoryPropertiesProvider.getIfAvailable();
        if (props == null) {
            return Health.unknown().withDetail("reason", "agentic.memory properties not assembled").build();
        }
        return Health.up()
                .withDetail("mode", "assembly-presence")
                .withDetail("properties", props.getClass().getSimpleName())
                .build();
    }
}
