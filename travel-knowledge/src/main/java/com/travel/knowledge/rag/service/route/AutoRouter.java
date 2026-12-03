package com.travel.knowledge.rag.service.route;

import org.springframework.stereotype.Component;

import java.util.List;

/**
 * CW-K4：自动路由策略（按 auto-router 配置返回 supervisor/agent 尝试序）。
 */
@Component
public class AutoRouter implements RagRouter {

    @Override
    public String name() {
        return "auto";
    }

    @Override
    public List<String> attemptOrder(String configuredAutoRouter) {
        String mode = configuredAutoRouter == null ? "supervisor" : configuredAutoRouter.trim().toLowerCase();
        return switch (mode) {
            case "agent" -> List.of("agent");
            case "heuristic" -> List.of();
            default -> List.of("supervisor");
        };
    }
}
