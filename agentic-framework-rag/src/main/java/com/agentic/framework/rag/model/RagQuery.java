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

    /** CJ-E5 轮一：宿主域意图载荷挂载点（框架不解释、不感知类型——解包 cast 一律在
     *  业务侧策略实现内；中立性：Object 载荷无业务 import）。 */
    public RagQuery withIntentPayload(Object payload) {
        java.util.Map<String, Object> merged = new java.util.LinkedHashMap<>(this.attrs);
        merged.put("intentPayload", payload);
        return new RagQuery(this.rawQuery, merged);
    }

    /** CJ-E5 轮一：宿主域意图载荷读取（业务侧自行 instanceof cast）。 */
    public Object intentPayload() {
        return attrs.get("intentPayload");
    }
}
