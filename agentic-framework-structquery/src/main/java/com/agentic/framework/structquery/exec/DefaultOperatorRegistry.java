package com.agentic.framework.structquery.exec;

import com.agentic.framework.structquery.model.StructQuerySpec;
import com.agentic.framework.structquery.schema.SchemaCatalog;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** CW-C3 → CX-C2：默认算子注册表（内置 COVERS → CoversPostFilter）。
 *  CX-C2：注册保序（LinkedHashMap+顺序表）支撑按字段分发首匹配语义。 */
public final class DefaultOperatorRegistry implements OperatorRegistry {

    private final Map<String, PostFilter> registry = new ConcurrentHashMap<>();
    /** 注册顺序（CX-C2 按字段分发首匹配面；key=大写算子名）。 */
    private final List<String> order = new java.util.concurrent.CopyOnWriteArrayList<>();   // CX-C2 审计修正：写读并发安全

    public DefaultOperatorRegistry() {
        register("COVERS", new CoversPostFilter());
    }

    @Override
    public void register(String op, PostFilter impl) {
        if (op != null && impl != null) {
            String key = op.toUpperCase();
            if (registry.putIfAbsent(key, impl) == null) {
                order.add(key);
            }
        }
    }

    /** 首注册恒胜（同名算子再次 register 被忽略）；要替换内建 COVERS 用 {@link #registerFirst} 前置。 */
    @Override
    public void registerFirst(String op, PostFilter impl) {
        if (op != null && impl != null) {
            String key = op.toUpperCase();
            registry.put(key, impl);
            order.remove(key);
            order.add(0, key);
        }
    }

    @Override
    public PostFilter resolve(SchemaCatalog.FieldSpec field, StructQuerySpec.Op op) {
        if (field == null || op == null) {
            return null;
        }
        for (String key : order) {
            PostFilter impl = registry.get(key);
            if (impl != null && impl.supports(field, op)) {
                return impl;
            }
        }
        return null;
    }

    @Override
    public PostFilter resolve(String op) {
        return op == null ? null : registry.get(op.toUpperCase());
    }
}
