package com.agentic.framework.rag.graph;

/**
 * BU-10：图边数据（GraphStorePort 载体）。
 */
public record GraphEdgeData(long srcId, long dstId, double weight, String edgeType) {
}
