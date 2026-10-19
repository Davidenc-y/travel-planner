package com.agentic.framework.rag.graph;

import java.util.Map;

/**
 * BU-10：图节点数据（GraphStorePort 载体——业务 Mapper 行的中立投影）。
 */
public record GraphNodeData(long id, String name, Map<String, String> attrs, String nodeType) {

    public GraphNodeData {
        attrs = attrs == null ? Map.of() : Map.copyOf(attrs);
    }

    /** Compatibility constructor for callers that only have one business attribute. */
    public GraphNodeData(long id, String name, String city, String nodeType) {
        this(id, name, city == null ? Map.of() : Map.of("city", city), nodeType);
    }
}
