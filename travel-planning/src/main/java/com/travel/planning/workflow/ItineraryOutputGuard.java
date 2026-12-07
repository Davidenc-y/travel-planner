package com.travel.planning.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.travel.common.util.JsonUtils;

/**
 * 2026-12-07 实弹修正：行程产物结构守卫。
 *
 * <p>判例：小时预算窗用尽时四个子代理的输出是异常文本（"Exception: LLM hourly token budget exceeded…"），
 * 行程图仍走完整合与思维导图节点，把异常文本当行程落库并返回成功（349 字的"行程"标为 GENERATED）。
 * 聊天路径在第一轮已按"全段降级=失败"处理，表单生成路径缺同款守卫。</p>
 *
 * <p>口径：路线段必须是结构化对象、至少一天、至少一个具名景点；预算段必须是结构化对象。
 * 不满足=模型调用未成功或输出损坏，调用方按生成失败处理（状态机标 FAILED、可续跑）。</p>
 */
public final class ItineraryOutputGuard {

    private ItineraryOutputGuard() {
    }

    /** @return null=通过；非 null=失败原因文案（可直接拼进用户可见提示）。 */
    public static String rejectReason(String itineraryJson) {
        if (itineraryJson == null || itineraryJson.isBlank()) {
            return "模型未返回行程内容，请稍后重试或使用继续生成";
        }
        JsonNode root;
        try {
            root = JsonUtils.getMapper().readTree(itineraryJson);
        } catch (Exception e) {
            return notStructured();
        }
        if (root == null || !root.isObject()) {
            return notStructured();
        }
        JsonNode plan = root.get("routePlan");
        if (plan == null || !plan.isObject()) {
            return notStructured();
        }
        JsonNode days = plan.get("days");
        if (days == null || !days.isArray() || days.isEmpty()) {
            return notStructured();
        }
        int named = 0;
        for (JsonNode day : days) {
            if (!day.isObject()) {
                return notStructured();
            }
            JsonNode attractions = day.get("attractions");
            if (attractions != null && attractions.isArray()) {
                for (JsonNode attraction : attractions) {
                    if (attraction.isObject() && attraction.hasNonNull("name")
                            && !attraction.get("name").asText().isBlank()) {
                        named++;
                    }
                }
            }
        }
        if (named == 0) {
            return notStructured();
        }
        JsonNode budget = root.get("budgetEstimate");
        if (budget == null || !budget.isObject()) {
            return notStructured();
        }
        return null;
    }

    /**
     * 节点产物是否为降级形态（不能当"已完成节点"落快照或注入续跑）：空、框架占位（Flux…/com.alibaba…）、
     * 异常文本（Exception 开头、含 LLMBudgetExceededException）、降级占位话术。
     */
    public static boolean isDegradedSection(String payload) {
        if (payload == null || payload.isBlank()) {
            return true;
        }
        String text = payload.trim();
        if (text.startsWith("Flux") || text.startsWith("com.alibaba.") || text.startsWith("Exception")) {
            return true;
        }
        if (text.contains("LLMBudgetExceededException")
                || text.contains(com.travel.domain.agent.support.DegradeMarkers.DEGRADED_PLACEHOLDER)) {
            return true;
        }
        // 单元素字符串数组且元素本身是异常文本
        return text.startsWith("[\"Exception");
    }

    private static String notStructured() {
        return "模型调用未成功或输出不完整（预算或供应商限流时常见），请稍后重试或使用继续生成";
    }
}
