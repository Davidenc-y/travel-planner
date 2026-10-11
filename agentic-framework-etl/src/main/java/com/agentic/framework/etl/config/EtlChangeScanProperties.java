package com.agentic.framework.etl.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * RK-4：ETL 内容 hash 对账扫描配置（travel.etl.change-scan.*，既有键零触碰）。
 *
 * <p>BF-9（E-68）：注册迁至 {@code FrameworkEtlAutoConfiguration}
 * #EnableConfigurationProperties 通道（原 @Component 退役防双注册——E-63）。</p>
 */
@Data
@ConfigurationProperties(prefix = "travel.etl.change-scan")
public class EtlChangeScanProperties {

    /** RK-4：对账扫描总开关（默认关；RK-5 重灌时临时置 true，验证完回关） */
    private boolean enabled = false;

    /** 单轮对账扫描条数上限（默认 500，与 yml change-scan.batch-size 对齐） */
    private int batchSize = 500;

    /** 扫描调度间隔（毫秒，默认 24h=86400000） */
    private long intervalMs = 86_400_000L;
}
