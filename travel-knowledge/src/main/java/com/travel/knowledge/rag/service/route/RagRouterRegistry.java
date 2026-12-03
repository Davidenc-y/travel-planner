package com.travel.knowledge.rag.service.route;

import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * CW-K4：RAG 路由策略注册表——按 {@link RagRouter#name()} 建 Map，重名直接抛 ISE 防止静默覆盖。
 */
@Component
public class RagRouterRegistry {

    private final Map<String, RagRouter> byName;

    public RagRouterRegistry(List<RagRouter> routers) {
        Map<String, RagRouter> m = new LinkedHashMap<>();
        if (routers != null) {
            for (RagRouter r : routers) {
                if (r == null || r.name() == null || r.name().isBlank()) {
                    throw new IllegalStateException("RagRouter name must not be blank");
                }
                RagRouter prev = m.putIfAbsent(r.name(), r);
                if (prev != null) {
                    throw new IllegalStateException("Duplicate RagRouter registration for name: " + r.name());
                }
            }
        }
        this.byName = Collections.unmodifiableMap(m);
    }

    public Optional<RagRouter> find(String name) {
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(byName.get(name.trim().toLowerCase()));
    }
}
