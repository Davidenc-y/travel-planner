package com.agentic.framework.rag.strategy;

/**
 * BU-9b：查询文本扩展端口（六扩展点之一）——检索前把 rawQuery 替换为扩展形式
 * （仅影响检索，路由/展示不变）。未注入时模板直通原文。
 */
public interface QueryExpanderPort {

    String expand(String rawQuery);
}
