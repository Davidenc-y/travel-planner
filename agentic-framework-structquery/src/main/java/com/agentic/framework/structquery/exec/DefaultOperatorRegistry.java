package com.agentic.framework.structquery.exec;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** CW-C3：默认算子注册表（内置 COVERS → CoversPostFilter）。 */
public final class DefaultOperatorRegistry implements OperatorRegistry {

    private final Map<String, PostFilter> registry = new ConcurrentHashMap<>();

    public DefaultOperatorRegistry() {
        register("COVERS", new CoversPostFilter());
    }

    @Override
    public void register(String op, PostFilter impl) {
        if (op != null && impl != null) {
            registry.put(op.toUpperCase(), impl);
        }
    }

    @Override
    public PostFilter resolve(String op) {
        return op == null ? null : registry.get(op.toUpperCase());
    }
}
