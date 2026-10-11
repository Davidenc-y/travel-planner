package com.agentic.framework.rag.core;

import java.util.List;

/** BE-7：检索器 SPI——一段流水线一个实现（BM25/KNN/自定义均可）。 */
public interface Retriever {
    /** 段名（qu/bm25/knn/rerank/gate），用于编排与延迟观测埋点。 */
    String segment();

    /**
     * BG-6（E-72）：SPI 语义标识——缺省与 segment() 同源（段名即业务键）。
     * 消费端 Spring Map 注入（key=beanName）后须按本方法 re-key 为业务索引，
     * 禁直接用 beanName 做业务键；实现方如需独立于段名的注册名可覆写。
     */
    default String name() { return segment(); }

    /** 执行检索；实现方自管索引连接，禁抛业务异常（失败返回空列表+日志）。 */
    List<RetrievedDoc> retrieve(RagQuery query, int topK);

    /** 默认启用；业务可按配置覆盖。 */
    default boolean enabled() { return true; }
}
