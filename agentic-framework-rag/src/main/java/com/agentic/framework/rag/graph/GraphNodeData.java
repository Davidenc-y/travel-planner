package com.agentic.framework.rag.graph;

/**
 * BU-10：图节点数据（GraphStorePort 载体——业务 Mapper 行的中立投影）。
 */
public record GraphNodeData(long id, String name, String city, String nodeType) {
}
