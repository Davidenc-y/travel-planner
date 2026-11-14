package com.agentic.framework.structquery;

import com.agentic.framework.structquery.schema.YmlSchemaCatalog;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * CN-D4a：结构化查询装配骨架（E-73 双条件：类路径 ObjectMapper + {@code
 * agentic.structquery.enabled=true}，matchIfMissing=false 默认休眠；每 @Bean
 * @ConditionalOnMissingBean 宿主可覆写先例）。
 *
 * <p>D4b+ 单元在六子包（model/schema/extract/validate/compile/exec，E-78）落地 SPI
 * 与实现后，本类扩 @Bean 面；CN-D5a 起 YmlSchemaCatalog 注册（缺省空目录=fail-closed）。</p>
 */
@AutoConfiguration
@ConditionalOnClass(ObjectMapper.class)
@ConditionalOnProperty(prefix = "agentic.structquery", name = "enabled",
        havingValue = "true", matchIfMissing = false)
@EnableConfigurationProperties({StructQueryProperties.class, YmlSchemaCatalog.class})
public class StructQueryAutoConfiguration {

    /** 骨架占位 Bean（共享 ObjectMapper 只读复用；@ConditionalOnMissingBean 宿主覆写面）。 */
    @Bean
    @ConditionalOnMissingBean
    public StructQueryProperties structQueryProperties() {
        return new StructQueryProperties();
    }

    /** CN-D5a：yml 声明式 SchemaCatalog（@EnableConfigurationProperties 绑定；缺省空目录）。 */
    @Bean
    @ConditionalOnMissingBean
    public YmlSchemaCatalog ymlSchemaCatalog() {
        return new YmlSchemaCatalog();
    }
}
