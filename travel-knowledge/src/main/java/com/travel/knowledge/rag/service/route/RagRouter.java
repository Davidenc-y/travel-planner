package com.travel.knowledge.rag.service.route;

import java.util.List;

/**
 * CW-K4：RAG 路由策略接口——不同路由模式各自实现，由 {@link RagRouterRegistry} 按 name 注册，
 * 重名注册直接抛 ISE（消除策略静默覆盖）。
 */
public interface RagRouter {

    /** 路由策略唯一名（如 auto / keyword_gated）。 */
    String name();

    /** 返回复杂查询下的路由尝试序（如 ["supervisor", "agent"] / ["agent"] / []）。 */
    List<String> attemptOrder(String configuredAutoRouter);
}
