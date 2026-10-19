package com.agentic.framework.rag.graph;

/**
 * BU-10/BV-8：图边数据（GraphStorePort 载体；edgeType 为中立字符串）。
 */
public record GraphEdgeData(long srcId, long dstId, double weight, String edgeType) {
}
