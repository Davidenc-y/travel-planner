package com.travel.knowledge.rag.service.route;

import org.springframework.stereotype.Component;

import java.util.List;

/**
 * CW-K4：关键词门控路由策略（不触发 LLM 路由，直接走启发式/静态策略）。
 */
@Component
public class KeywordGatedRouter implements RagRouter {

    @Override
    public String name() {
        return "keyword_gated";
    }

    @Override
    public List<String> attemptOrder(String configuredAutoRouter) {
        return List.of();
    }
}
