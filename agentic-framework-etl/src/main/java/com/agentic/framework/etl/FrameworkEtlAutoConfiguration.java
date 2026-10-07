package com.agentic.framework.etl;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

/**
 * BE-8：框架 ETL 装配壳（方案附录 A 同构；E-63 防双注册）。
 *
 * <p>零 @Bean：EtlChannel SPI 实现按方案留业务侧（AttractionEtlServiceImpl 等），经知识服务
 * 组件扫描装配；本壳仅叠加 agentic.framework.etl.enabled 总开关（缺省 true=现状等价）。</p>
 */
@AutoConfiguration
@ConditionalOnProperty(prefix = "agentic.framework.etl", name = "enabled", havingValue = "true", matchIfMissing = true)
public class FrameworkEtlAutoConfiguration {
    // 修订2：仅装配 com.agentic.framework.* 新包 SPI；平移类保留 @Component 走组件扫描；一切 @Bean 加 @ConditionalOnMissingBean 防双注册
}
