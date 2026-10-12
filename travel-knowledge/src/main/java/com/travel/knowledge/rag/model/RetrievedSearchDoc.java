package com.travel.knowledge.rag.model;

import com.agentic.framework.rag.core.RetrievedDoc;

/**
 * BL-5a：RetrievedDoc 业务子类（E-98 方向固定+实现自由）——SearchResult→框架检索面的
 * 适配载体（id=docId、content=snippet、score=score 映射；Hybrid/Naive 两策略适配器转换点
 * 构造）。SearchResult 本体不直接继承：API 序列化面（RagController R&lt;List&lt;SearchResult&gt;&gt;）
 * 零触碰=P0㉔ 输出契约冻结；float/double 类型错位与 lombok @Builder 链改造风险规避。
 */
public final class RetrievedSearchDoc extends RetrievedDoc {

    /** 源载体引用（策略内回流场景免二次映射；序列化面不暴露——无 getter 输出）。 */
    private final SearchResult source;

    public RetrievedSearchDoc(SearchResult source) {
        super(source.getDocId(), source.getSnippet(), (float) source.getScore());
        this.source = source;
    }

    public SearchResult source() {
        return source;
    }
}
