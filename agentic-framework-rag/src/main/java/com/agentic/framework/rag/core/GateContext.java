package com.agentic.framework.rag.core;

import java.util.List;

/**
 * BE-7：门控裁决上下文（附录 A judge(ctx) 的 ctx 载体；最小实现=查询+候选产物）。
 */
public record GateContext(String query, List<RetrievedDoc> candidates) {
}
