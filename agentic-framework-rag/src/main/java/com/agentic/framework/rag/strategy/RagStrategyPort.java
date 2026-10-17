package com.agentic.framework.rag.strategy;

import com.agentic.framework.rag.model.RagQuery;
import com.agentic.framework.rag.model.RagResult;

import java.util.List;

/**
 * BU-9b：RAG 策略端口（RagDispatcher 薄适配消费面）——getType+retrieve。
 * 四业务实现经框架骨架承接后以此面注册（注册表 E-72 Map re-key 复用）。
 */
public interface RagStrategyPort {

    /** 策略类型标识（naive / hybrid / self_rag / corrective_rag） */
    String getType();

    List<? extends RagResult> retrieve(RagQuery query, int topK);
}
