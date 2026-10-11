package com.agentic.framework.etl.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 框架 ETL 配置属性（BG-4a，前缀 {@code agentic.etl.*}——E-71 全覆盖铁律）。
 *
 * <p>面向新部署的声明面，缺省值镜像既有 {@code travel.etl.change-scan.*}
 * （EtlChangeScanProperties，旧类保留不删——红线⑬ 精神：BG 只加不删防断链）。
 * 既有部署旧键经 BG-5 兼容层双读继续生效（§六：同一决策点禁混用两种机制）。</p>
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
    private int scanBatchSize = 500;

    /** 扫描间隔毫秒镜像（travel.etl.change-scan.interval-ms 缺省 86400000=24h）。 */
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
