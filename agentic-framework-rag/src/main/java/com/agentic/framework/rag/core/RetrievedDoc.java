package com.agentic.framework.rag.core;

/**
 * BE-7：检索单元载体（方案附录 A 引用类型；附录未给字段定义，最小实现=id/内容/得分）。
 */
public record RetrievedDoc(String id, String content, float score) {
}
