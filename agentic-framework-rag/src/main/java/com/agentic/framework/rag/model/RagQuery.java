package com.agentic.framework.rag.model;

import java.util.Map;

/**
 * BU-9a：RAG 查询中立面（R18）——rawQuery+泛化 attrs（topK/ragType/会话上下文等
 * 经 attrs Map 传递，框架不感知旅游语义）。BU-9b RagRouteDecider/AbstractRagStrategy
 * 的输入面。
 */
public record RagQuery(String rawQuery, Map<String, Object> attrs) {

    public RagQuery {
        attrs = attrs == null ? Map.of() : Map.copyOf(attrs);
    }

    public static RagQuery of(String rawQuery) {
        return new RagQuery(rawQuery, Map.of());
    }
}
