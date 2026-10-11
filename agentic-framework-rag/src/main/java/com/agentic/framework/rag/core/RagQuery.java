package com.agentic.framework.rag.core;

/**
 * BE-7：检索查询载体（方案附录 A {@link Retriever} 骨架引用类型；附录未给字段定义，
 * 最小实现=query 文本；E-62 冻结约束接口签名，载体字段扩展经新增 record 承载）。
 */
public record RagQuery(String text) {
}
