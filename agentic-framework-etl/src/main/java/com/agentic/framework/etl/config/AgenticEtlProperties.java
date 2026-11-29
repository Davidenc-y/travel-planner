package com.agentic.framework.etl.config;

import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 框架 ETL 配置属性（BG-4a，前缀 {@code agentic.etl.*}——E-71 全覆盖铁律）。
 *
 * <p>面向新部署的声明面，缺省值镜像既有业务键域缺省（迁移期旧键已退役，现单读 `agentic.*`）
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

    /** 扫描首轮延迟毫秒（agentic.etl.scan-initial-delay-ms 缺省 600000=CQ-A1 伴生：boot 后 10 分钟才首轮对账，
     * 避让 boot 关键段与评测起跑窗；回退 0=立即）。 */
    @Min(0)
    private long scanInitialDelayMs = 600_000L;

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

    public long getScanInitialDelayMs() {
        return scanInitialDelayMs;
    }

    public void setScanInitialDelayMs(long scanInitialDelayMs) {
        this.scanInitialDelayMs = scanInitialDelayMs;
    }
}
