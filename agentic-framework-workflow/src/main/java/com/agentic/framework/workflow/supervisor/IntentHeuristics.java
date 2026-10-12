package com.agentic.framework.workflow.supervisor;

/**
 * 规划/回顾启发式判定契约（BK-6d/R17：实现 PlanningHeuristics 迁 travel-chat-domain，
 * 词表消费（ChatWordLists/Markers）随实现在业务侧；路由决策判定无词表依赖，保持接口静态）。
 */
public interface IntentHeuristics {

    /**
     * F77/B4-2：疑似规划类请求（避免对画像查询/闲聊等非规划问题多花一次整图调用）。
     */
    boolean looksLikePlanningRequest(String userInput);

    /**
     * F85：回顾类问题判定（变更型必须 false）。
     */
    boolean isRecallQuery(String userInput);

    /** 路由决策形如 ["agent"] / ["FINISH"] / [] / FINISH，不当作最终回答（无词表，契约静态）。 */
    static boolean looksLikeRoutingDecision(String text) {
        String t = text == null ? "" : text.trim();
        if ("FINISH".equalsIgnoreCase(t) || "[]".equals(t)) {
            return true;
        }
        return t.startsWith("[") && t.endsWith("]");
    }
}
