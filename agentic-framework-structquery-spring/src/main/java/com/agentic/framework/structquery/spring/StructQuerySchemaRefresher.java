package com.agentic.framework.structquery.spring;

import com.agentic.framework.structquery.schema.DefaultSchemaRegistry;
import com.agentic.framework.structquery.schema.YmlSchemaCatalog;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.context.environment.EnvironmentChangeEvent;
import org.springframework.core.env.Environment;

import java.util.Map;

/**
 * CX-F8 op1：structquery schema 热更刷新器——监听 EnvironmentChangeEvent，命中
 * {@code agentic.structquery.entities} 前缀键时经 Binder 重绑整表，stage 校验
 * （DefaultSchemaRegistry.create fail-fast）成功后 {@code Default.replace} 整表交换；
 * 失败保留旧表（staged 语义=回滚面）。非命中前缀零动作。
 */
@Slf4j
public class StructQuerySchemaRefresher implements
        org.springframework.context.ApplicationListener<EnvironmentChangeEvent> {

    static final String PREFIX = "agentic.structquery.entities";

    private final com.agentic.framework.structquery.schema.SchemaRegistry.Default registry;
    private final Environment environment;

    public StructQuerySchemaRefresher(
            com.agentic.framework.structquery.schema.SchemaRegistry.Default registry,
            Environment environment) {
        this.registry = registry;
        this.environment = environment;
    }

    @Override
    public void onApplicationEvent(EnvironmentChangeEvent event) {
        boolean hit = event.getKeys() != null && event.getKeys().stream()
                .anyMatch(k -> k != null && k.startsWith(PREFIX));
        if (!hit) {
            return; // 非命中前缀零动作
        }
        try {
            Map<String, YmlSchemaCatalog> entities = org.springframework.boot.context.properties.bind.Binder
                    .get(environment)
                    .bind(PREFIX, org.springframework.boot.context.properties.bind.Bindable
                            .mapOf(String.class, YmlSchemaCatalog.class))
                    .orElseGet(Map::of);
            com.agentic.framework.structquery.schema.DefaultSchemaRegistry
                    .create(entities); // fail-fast 校验（stage；异常=旧表保留）
            registry.replace(entities); // stage 成功才整表交换（失败保留旧表）
            log.info("[StructQuery] schema 热更完成: entities={}", entities.size());
        } catch (Exception e) {
            log.warn("[StructQuery] schema 热更失败（保留旧表）: err={}", e.getMessage());
        }
    }
}
