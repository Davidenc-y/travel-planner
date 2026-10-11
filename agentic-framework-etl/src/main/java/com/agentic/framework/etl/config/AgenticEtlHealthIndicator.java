package com.agentic.framework.etl.config;

import com.agentic.framework.etl.core.EtlChannel;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;

/**
 * 框架 ETL 健康指示器（BG-4b）：变更扫描通道参数状态面。
 *
 * <p>通道执行体（ReindexEtlChannel/CacheInvalidateEtlChannel+Rabbit/Redis Stream 兜底）
 * 滞留业务侧，框架类路径无可 ping 的通道 bean——探针取零依赖配置态：回显扫描通道参数
 * （scan-enabled 缺省 false=合法稳态非故障）。形态论证与 stream 模块同源（BE-5b/BE-8
 * 选择性装配约束禁 AutoConfig 强注业务依赖 bean）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public class AgenticEtlHealthIndicator implements HealthIndicator {

    private final AgenticEtlProperties properties;

    public AgenticEtlHealthIndicator(AgenticEtlProperties properties) {
        this.properties = properties;
    }

    @Override
    public Health health() {
        if (properties.getScanBatchSize() <= 0 || properties.getScanIntervalMs() <= 0) {
            return Health.down()
                    .withDetail("reason", "scan batchSize/intervalMs must be positive")
                    .withDetail("scanBatchSize", properties.getScanBatchSize())
                    .withDetail("scanIntervalMs", properties.getScanIntervalMs())
                    .build();
        }
        return Health.up()
                .withDetail("scanChannel", properties.isScanEnabled() ? "enabled" : "disabled(default)")
                .withDetail("scanBatchSize", properties.getScanBatchSize())
                .withDetail("scanIntervalMs", properties.getScanIntervalMs())
                .build();
    }
}
