package com.travel.knowledge.config;

import org.springframework.validation.annotation.Validated;
import jakarta.validation.constraints.Min;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * ETL 并行化配置（F119）：travel.etl.*。
 */
@Data
@Component
@Validated
@ConfigurationProperties(prefix = "travel.etl")
public class EtlProperties {

    /** 每批未索引扫描上限（默认 100，与 yml travel.etl.batch-size 对齐） */
    @Min(1)
    private int batchSize = 100;

    /** ETL 并行度（默认 4，范围 1~8） */
    @Min(1)
    private int parallelism = 4;

    /** DashScope Embedding 每秒调用上限（默认 4 QPS；并行首要在并行度，此处做全局节流） */
    @Min(1)
    private int embeddingQps = 4;

    /** 单条 ETL 限流等待/执行兜底（毫秒，默认 60s） */
    private long timeoutMs = 60_000L;

    /** CV-B5（op2）：手动扫描开关（内部端点 POST /etl/scan；默认 true） */
    private boolean scanManualEnabled = true;

    public boolean isScanManualEnabled() {
        return scanManualEnabled;
    }

    public void setScanManualEnabled(boolean scanManualEnabled) {
        this.scanManualEnabled = scanManualEnabled;
    }

    /** CV-B1：outbox 嵌套段（键 travel.etl.outbox.*） */
    private final Outbox outbox = new Outbox();

    public Outbox getOutbox() {
        return outbox;
    }

    /** CV-B1（op2）：outbox 守卫配置载体（同文件嵌套类先例=AgenticStreamProperties.DeleteCancel）。 */
    public static class Outbox {
        /** 重索引 FAILED 累计次数上限（≥上限置 DEAD 停止空转重投，留人工回放）。 */
        private int maxRetry = 5;

        public int getMaxRetry() {
            return maxRetry;
        }

        public void setMaxRetry(int maxRetry) {
            this.maxRetry = maxRetry;
        }
    }
}
