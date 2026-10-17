package com.agentic.framework.rag.strategy;

import com.agentic.framework.rag.model.RagResult;

import java.util.List;

/**
 * BU-9b：结果补全端口（六扩展点之一）——业务侧实现（如结构化事实补全器），
 * 泛型绑定业务结果类型。未注入时模板直通。
 */
public interface ResultEnricherPort<T extends RagResult> {

    List<T> enrich(List<T> results);
}
