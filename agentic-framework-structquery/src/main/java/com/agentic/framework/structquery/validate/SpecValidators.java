package com.agentic.framework.structquery.validate;

import com.agentic.framework.structquery.schema.SchemaCatalog;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/** CX-C4：按 catalog 的 SpecValidator 工厂（entityName 为键的 ConcurrentHashMap 缓存；
 *  多实体 catalog 各自持独立校验器，防跨实体白名单串扰）。 */
public final class SpecValidators {

    private SpecValidators() {}

    /** 返回 cat → DefaultSpecValidator(cat, allowSqlOnly) 工厂（缓存键=cat.entityName()）。 */
    public static Function<SchemaCatalog, SpecValidator> perCatalog(boolean allowSqlOnly) {
        Map<String, SpecValidator> cache = new ConcurrentHashMap<>();
        return cat -> cache.computeIfAbsent(
                cat.entityName() == null ? "" : cat.entityName(),
                k -> new DefaultSpecValidator(cat, allowSqlOnly));
    }
}
