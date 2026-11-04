package com.agentic.framework.trace.health;

import com.agentic.framework.trace.config.AgenticTraceProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;

/**
 * CJ-C5：Trace Agentic 健康指示器——store 类型上报面。
 *
 * <p>store=log → UP(detail store=log)；store=mysql → TraceStore SPI 无可探方法
 * （save/saveBatch 均写面、无 SELECT 1 探针面）→ 按方案允许的降级只报 store 类型；
 * buffer 使用率面不存在（LogTraceStore 无暴露队列/容量读点，CJ-C4 clamp 同族披露）。
 * 纯观测增量：永 DOWN 化会污染 /actuator/health——本指示器仅类型上报恒 UP。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public class AgenticTraceHealthIndicator implements HealthIndicator {

    private final ObjectProvider<AgenticTraceProperties> propsProvider;

    public AgenticTraceHealthIndicator(ObjectProvider<AgenticTraceProperties> propsProvider) {
        this.propsProvider = propsProvider;
    }

    @Override
    public Health health() {
        AgenticTraceProperties props = propsProvider.getIfAvailable();
        if (props == null) {
            return Health.unknown().withDetail("reason", "no AgenticTraceProperties in context").build();
        }
        try {
            return Health.up()
                    .withDetail("store", props.getStore())
                    .withDetail("probe", "type-only (TraceStore SPI has no probe method; LogTraceStore has no buffer face)")
                    .build();
        } catch (Exception ex) {
            return Health.down(ex).build();
        }
    }
}
