package com.agentic.framework.rag.strategy;

import com.agentic.framework.rag.model.RagResult;

import java.util.List;

/**
 * BU-9b：候选筛选端口（六扩展点之一）——统一出口的质量截断面；
 * 实现异常时模板回退顺序截断。
 */
public interface CandidateFilterPort<T extends RagResult> {

    List<T> select(List<T> candidates, int topK);
}
