package com.agentic.framework.rag.graph;

import java.util.List;

/**
 * BU-10：图数据存取端口（loadNodes/loadEdges/clearDirty）——业务双 Mapper 适配
 * （实现细节=MyBatis 留业务，与 TurnStateStore〔CJ-C3 已删死 SPI〕同族形态）。
 */
public interface GraphStorePort {

    List<GraphNodeData> loadNodes();

    List<GraphEdgeData> loadEdges();

    /** 脏节点 id 查询（空=无可清理） */
    List<Long> dirtyNodeIds();

    /** 脏标记清理（图刷新后；实现侧幂等） */
    void clearDirty(List<Long> nodeIds);
}
