package com.agentic.framework.rag.graph;

import java.util.Map;

/**
 * BU-10：图节点数据（GraphStorePort 载体——业务 Mapper 行的中立投影）。
 */
public record GraphNodeData(long id, String name, Map<String, String> attrs, String nodeType) {

    public GraphNodeData {
        attrs = attrs == null ? Map.of() : Map.copyOf(attrs);
    }

    // CM-E6：兼容构造器（单业务属性硬编码 "city" 键）删除——唯一消费点
    // AttractionGraphStoreAdapter 改 Map 形态（业务键=cityAttrKey 参数化面）。
}
