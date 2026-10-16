package com.agentic.framework.etl.config;

import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 框架 ETL 配置属性（BG-4a，前缀 {@code agentic.etl.*}——E-71 全覆盖铁律）。
 *
 * <p>面向新部署的声明面，缺省值镜像既有 {@code travel.etl.change-scan.*} 键域缺省
 * （BO-2b：legacy EtlChangeScanProperties 已删除；scan- 前缀异名对经桥接三精确规则
 * 逐键承接，R6 语义映射表）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Validated
@ConfigurationProperties(prefix = "agentic.etl")
public class AgenticEtlProperties {

    /** 框架 ETL 装配总开关（缺省 true=现状开；复合注解 @ConditionalOnAgenticEtl 同源消费）。 */
    private boolean enabled = true;

    /** 变更扫描通道开关镜像（travel.etl.change-scan.enabled 缺省 false——E-33 现状等价）。 */
    private boolean scanEnabled = false;

    /** 扫描批大小镜像（travel.etl.change-scan.batch-size 缺省 500）。 */
    @Min(1)
    private int scanBatchSize = 500;

    /** 扫描间隔毫秒镜像（travel.etl.change-scan.interval-ms 缺省 86400000=24h）。 */
    @Min(1)
    private long scanIntervalMs = 86_400_000L;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isScanEnabled() {
        return scanEnabled;
    }

    public void setScanEnabled(boolean scanEnabled) {
        this.scanEnabled = scanEnabled;
    }

    public int getScanBatchSize() {
        return scanBatchSize;
    }

    public void setScanBatchSize(int scanBatchSize) {
        this.scanBatchSize = scanBatchSize;
    }

    public long getScanIntervalMs() {
        return scanIntervalMs;
    }

    public void setScanIntervalMs(long scanIntervalMs) {
        this.scanIntervalMs = scanIntervalMs;
    }
}
