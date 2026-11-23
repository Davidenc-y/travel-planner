package com.agentic.framework.structquery;

import com.agentic.framework.structquery.schema.YmlSchemaCatalog;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * CN-D4a：结构化查询装配骨架（E-73 双条件：类路径 ObjectMapper + {@code
 * agentic.structquery.enabled=true}，matchIfMissing=false 默认休眠）。
 *
 * <p>D4b+ 单元在六子包（model/schema/extract/validate/compile/exec，E-78）落地 SPI
 * 与实现后，本类扩 @Bean 面；CN-D5a 起 YmlSchemaCatalog 注册（缺省空目录=fail-closed）。</p>
 *
 * <p>CT-audit2（P0，激活面首弹）：原显式 {@code @Bean ymlSchemaCatalog()} 与
 * {@code @EnableConfigurationProperties(YmlSchemaCatalog.class)} 双注册同类 bean
 * （后者注册名={@code agentic.structquery.schemas-FQCN}）——enabled=false 时整类
 * 跳过故从未暴露，首次 enabled=true 激活即单注入歧义杀 boot（宿主 structQueryExecutor
 * required single bean but found 2）。修复=删冗余 @Bean（Boot 惯例二者取一；
 * {@code @EnableConfigurationProperties} 即注册+绑定，且天然支持宿主同名覆写）。
 * StructQueryProperties 同构双注册一并删除（同类风险，消费面零按名引用实证）。</p>
 */
@AutoConfiguration
@ConditionalOnClass(ObjectMapper.class)
@ConditionalOnProperty(prefix = "agentic.structquery", name = "enabled",
        havingValue = "true", matchIfMissing = false)
@EnableConfigurationProperties({StructQueryProperties.class, YmlSchemaCatalog.class})
public class StructQueryAutoConfiguration {
    // beans 由 @EnableConfigurationProperties 注册（CT-audit2：禁再叠加显式 @Bean=双注册歧义）
}
