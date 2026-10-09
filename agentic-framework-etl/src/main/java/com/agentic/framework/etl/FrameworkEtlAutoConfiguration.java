package com.agentic.framework.etl;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * 框架 ETL 装配（BE-8 壳，BF-9 实质化；E-68/E-70）。
 *
 * <p>Properties 通道：EtlChangeScanProperties（{@code travel.etl.change-scan.*} 既有键绑定，
 * 键零触碰）注册迁至本类 @EnableConfigurationProperties（原 @Component 走 knowledge 扫描退役）。
 * 零 @Bean 维持：EtlChannel SPI 实现按方案留业务侧（BF-7a 已挂接 ReindexEtlChannel/
 * CacheInvalidateEtlChannel 双通道），本模块无上下文无关的可注册 bean。</p>
 */
@AutoConfiguration
@ConditionalOnProperty(prefix = "agentic.framework.etl", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(EtlChangeScanProperties.class)
public class FrameworkEtlAutoConfiguration {
    // BF-9：E-68 实质化=Properties 通道（零 @Bean 原因盘点见类 Javadoc）
}
