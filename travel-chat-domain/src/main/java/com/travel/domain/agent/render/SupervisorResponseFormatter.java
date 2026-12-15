package com.travel.domain.agent.render;
import com.travel.domain.agent.executors.SupervisorGraphExecutor;
import com.travel.domain.agent.executors.SupervisorStreamExecutor;
import com.travel.domain.agent.executors.AbstractSupervisorExecutor;
import com.travel.domain.agent.executors.DirectAnswerExecutor;
import com.travel.domain.agent.executors.StreamRouteSupport;
import com.travel.domain.agent.render.TravelSupervisorResponseRenderer;
import com.travel.domain.agent.render.SupervisorResponseSupport;
import com.travel.domain.agent.render.SectionLabels;
import com.travel.domain.agent.guard.QuotaShortCircuitInterceptor;
import com.travel.domain.agent.guard.RateLimitDegradeInterceptor;
import com.travel.domain.agent.guard.CircuitExemptions;
import com.travel.domain.agent.support.PlanningHeuristics;
import com.travel.domain.agent.support.DestinationContext;
import com.travel.domain.agent.support.DoneKeys;
import com.agentic.framework.core.content.UserFence;
import com.travel.domain.agent.support.DegradeMarkers;
import com.travel.domain.agent.TravelSupervisorAgent;
import com.travel.domain.agent.AbstractReactSubAgent;

import com.fasterxml.jackson.databind.JsonNode;
import com.agentic.framework.core.util.JsonOps;

import java.util.ArrayList;
import java.util.List;

/**
 * F27：把子 Agent 输出的 JSON 排版为面向用户的可读文本。
 *
 * <p>原始 response 是把四个子 Agent 的 JSON 原样拼接（内嵌 JSON 导致大量 {@code \"} 转义、
 * 可读性差）。本排版器解析各段 JSON 后渲染为自然语言文本；解析失败或结构不符时
 * 回退原始文本，保证内容不丢失。</p>
 */
public final class SupervisorResponseFormatter {

    /** CL-C4：节标签读取（SectionLabels 静态承载 yml 单源；缺键=ISE fail-fast，禁字面回退）。 */
    private static String label(String key) {
        return com.travel.domain.agent.render.SectionLabels.get(key);
    }


    private SupervisorResponseFormatter() {
    }

    /**
     * 按段落标题排版。raw 为空返回 null；解析失败回退 cleaned 原文。
     */
    public static String format(String title, String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String cleaned = raw.trim();
        // CM-B4：降级 JSON 统一收口——对象 && 含 error 键 && 不含 days（attractions/budget
        // 段同型判定=入口统一承接）→ SECTION_UNAVAILABLE（旧 face=原 JSON 原样返回缺陷）。
        JsonNode errorNode = parse(cleaned);
        if (errorNode != null && errorNode.isObject() && errorNode.has("error")
                && !errorNode.has("days")) {
            return com.travel.domain.agent.support.DegradeMarkers.SECTION_UNAVAILABLE;
        }
        // M3-2/P2-10：按 state key 分派（标题仅供展示，不参与逻辑）
        return switch (title) {
            case "preference" -> formatPreference(cleaned);
            case "attractions" -> formatAttractions(cleaned);
            case "routePlan" -> formatRoutePlan(cleaned);
            case "budgetEstimate" -> formatBudget(cleaned);
            default -> cleaned;
        };
    }

    private static JsonNode parse(String text) {
        try {
            return JsonOps.getMapper().readTree(text);
        } catch (Exception e) {
            return null;
        }
    }

    // ==================== 偏好分析 ====================

    private static String formatPreference(String json) {
        JsonNode node = parse(json);
        if (node == null || !node.isObject()) {
            return json;
        }
        List<String> items = new ArrayList<>();
        addPreference(items, "目的地", node.get("destination"));
        addPreference(items, "天数", node.get("days"));
        addPreference(items, "预算", node.get("budget"));
        addPreference(items, "兴趣", node.get("interests"));
        addPreference(items, "出行人员", node.get("party"));
        // R9 豁免定版：travelStyle=done 载荷输出契约字段名（P0⑬/㉑ 冻结面）——命名中立化禁触
        addPreference(items, "出行风格", node.get("travelStyle"));
        addPreference(items, "特殊需求", node.get("specialNeeds"));
        // CY-D6 op b：偏好缺省观测——兴趣与出行风格均空（写入点恒守卫）
        if (com.agentic.framework.trace.core.TraceContext.active()
                && isBlankPreference(node.get("interests"))
                && isBlankPreference(node.get("travelStyle"))) {
            com.agentic.framework.trace.core.TraceContext.current().attribute("pref.defaulted", "true");
        }
        return items.isEmpty() ? json : String.join("；", items);
    }

    /** CY-D6 op b：偏好槽位空判定（缺省/空串/“未指定”占位均算空）。 */
    private static boolean isBlankPreference(com.fasterxml.jackson.databind.JsonNode value) {
        if (value == null || value.isNull()) {
            return true;
        }
        String text = nodeText(value);
        return text == null || text.isBlank() || "未指定".equals(text);
    }

    private static void addPreference(List<String> items, String label, JsonNode value) {
        if (value == null || value.isNull()) {
            return;
        }
        String text = nodeText(value);
        if (text == null || text.isBlank() || "null".equals(text)) {
            return;
        }
        items.add(label + "：" + text);
    }

    /** 数组按顿号连接；空值/空数组补"未指定"。 */
    private static String nodeText(JsonNode value) {
        if (value == null || value.isNull()) {
            return "未指定";
        }
        if (value.isArray()) {
            List<String> parts = new ArrayList<>();
            for (JsonNode item : value) {
                if (!item.isNull() && !item.asText().isBlank()) {
                    parts.add(item.asText());
                }
            }
            return parts.isEmpty() ? "未指定" : String.join("、", parts);
        }
        String t = value.asText();
        return t == null || t.isBlank() ? "未指定" : t;
    }

    // ==================== 推荐景点 ====================

    private static String formatAttractions(String json) {
        JsonNode node = parse(json);
        if (node == null || !node.isArray()) {
            return json;
        }
        if (node.isEmpty()) {
            return com.travel.domain.agent.support.DegradeMarkers.NO_RECOMMENDATION;
        }
        List<String> lines = new ArrayList<>();
        int idx = 1;
        for (JsonNode item : node) {
            StringBuilder head = new StringBuilder(idx + ". " + safe(item.get("name")));
            List<String> attrs = new ArrayList<>();
            addAttr(attrs, safe(item.get("type")));
            addAttr(attrs, safe(item.get("duration")));
            addAttr(attrs, cost(item.get("cost")));
            addAttr(attrs, rating(item.get("rating")));
            if (!attrs.isEmpty()) {
                head.append("（").append(String.join("·", attrs)).append("）");
            }
            lines.add(head.toString());
            String reason = safe(item.get("reason"));
            if (!reason.isBlank()) {
                lines.add("   推荐理由：" + reason);
            }
            idx++;
        }
        return String.join("\n", lines);
    }

    private static void addAttr(List<String> attrs, String text) {
        if (text != null && !text.isBlank()) {
            attrs.add(text);
        }
    }

    /**
     * CN-C1（E-174 立法）：数值 0 =缺失——0/0元/0元/人/免费 均不输出（宁可少说不输出无据）。
     * freeEntry 可达性预检（02 复审第二轮）：routePlan item 面 freeEntry 键不可达（上游
     * 检索面 KnowledgeRetrievalServiceImpl 写 ticketPrice:0 不透传键）→ 分支二=免费断言
     * 一律不产出（19-key 冻结不扩）。
     */
    public static String cost(JsonNode value) {
        if (value == null || value.isNull() || isZeroLike(value)) {
            return "";
        }
        String text = numberText(value);
        if ("免费".equals(text.trim())) {
            return ""; // E-174：免费断言须 freeEntry==1 支撑，输入面不可达=不输出
        }
        return withYuan(text); // CM-B3：末字符数字才追"元"（"50元/人" 形态不重复后缀）
    }

    /** CN-C1（E-174）：评分 0=缺失（不输出"评分0"）。 */
    public static String rating(JsonNode value) {
        if (value == null || value.isNull() || isZeroLike(value)) {
            return "";
        }
        return "评分" + value.asText();
    }

    /** CN-C1：0 值判定——数值节点 ==0.0；文本节点 0/0元/0元/人 三形。 */
    private static boolean isZeroLike(JsonNode value) {
        if (value.isNumber()) {
            return value.doubleValue() == 0.0d;
        }
        String t = value.asText("").trim();
        return t.equals("0") || t.equals("0元") || t.equals("0元/人");
    }

    // ==================== 每日行程 ====================

    private static String formatRoutePlan(String json) {
        JsonNode node = parse(json);
        if (node == null || !node.isObject() || !node.has("days") || !node.get("days").isArray()) {
            return json;
        }
        JsonNode days = node.get("days");
        if (days.isEmpty()) {
            return "暂无具体行程安排";
        }
        List<String> lines = new ArrayList<>();
        for (JsonNode day : days) {
            String dayNo = day.hasNonNull("day") ? day.get("day").asText() : "?";
            String date = day.hasNonNull("date") ? day.get("date").asText() : "";
            String summary = day.hasNonNull("summary") ? day.get("summary").asText() : "";
            StringBuilder head = new StringBuilder("第").append(dayNo).append("天");
            if (!date.isBlank()) {
                head.append("（").append(date).append("）");
            }
            if (!summary.isBlank()) {
                head.append("：").append(summary);
            }
            lines.add(head.toString());

            JsonNode attrs = day.get("attractions");
            if (attrs != null && attrs.isArray()) {
                for (JsonNode attr : attrs) {
                    String name = safe(attr.get("name"));
                    String timeSlot = safe(attr.get("timeSlot"));
                    String c = cost(attr.get("cost"));
                    String notes = safe(attr.get("notes"));
                    StringBuilder line = new StringBuilder("  - ");
                    if (!timeSlot.isBlank()) {
                        line.append(timeSlot).append(" ");
                    }
                    line.append(name);
                    if (!c.isBlank()) {
                        line.append("（").append(c).append("）");
                    }
                    lines.add(line.toString());
                    if (!notes.isBlank()) {
                        lines.add("    " + label("notes") + "：" + notes);
                    }
                }
            }

            String transport = safe(day.get("transportMode"));
            if (!transport.isBlank()) {
                lines.add("  " + label("transport") + "：" + transport);
            }
            String hotel = safe(day.get("hotelSuggestion"));
            if (!hotel.isBlank()) {
                lines.add("  " + label("hotel-suggestion") + "：" + hotel);
            }
        }
        return String.join("\n", lines);
    }

    // ==================== 预算估算 ====================

    private static String formatBudget(String json) {
        JsonNode node = parse(json);
        if (node == null || !node.isObject()) {
            return json;
        }
        List<String> lines = new ArrayList<>();
        String total = node.hasNonNull("totalCost") ? withYuan(numberText(node.get("totalCost"))) : "";
        String per = node.hasNonNull("perPersonCost") ? withYuan(numberText(node.get("perPersonCost"))) : "";
        String currency = node.hasNonNull("currency") ? node.get("currency").asText() : "";

        StringBuilder head = new StringBuilder(label("total-cost") + "：").append(total);
        List<String> extra = new ArrayList<>();
        if (!currency.isBlank()) {
            extra.add(currency);
        }
        if (!per.isBlank()) {
            extra.add(label("per-person") + per);
        }
        if (!extra.isEmpty()) {
            head.append("（").append(String.join("，", extra)).append("）");
        }
        lines.add(head.toString());

        addBudgetItem(lines, label("ticket"), node.get("ticketCost"));
        addBudgetItem(lines, label("meal"), node.get("mealCost"));
        addBudgetItem(lines, label("transport"), node.get("transportCost"));
        addBudgetItem(lines, label("hotel"), node.get("hotelCost"));
        addBudgetItem(lines, label("other"), node.get("otherCost"));

        String notes = safe(node.get("notes"));
        if (!notes.isBlank()) {
            lines.add(label("note") + "：" + notes);
        }
        return String.join("\n", lines);
    }

    private static void addBudgetItem(List<String> lines, String label, JsonNode value) {
        if (value == null || value.isNull()) {
            return;
        }
        lines.add("  - " + label + "：" + withYuan(numberText(value)));
    }

    // ==================== 通用 ====================

    /** 数值文本：整数去掉 .0，浮点保留小数。 */
    private static String numberText(JsonNode value) {
        if (value == null || value.isNull()) {
            return "";
        }
        if (value.isIntegralNumber()) {
            return value.asLong() + "";
        }
        if (value.isFloatingPointNumber()) {
            double d = value.asDouble();
            if (d == Math.floor(d) && !Double.isInfinite(d)) {
                return (long) d + "";
            }
            return value.asText();
        }
        return value.asText();
    }

    /** CM-B3：费用后缀统一——t 非空且末字符为数字才追加"元"；否则原样返回
     *  （"免费"/"50元/人"/"50-80" 形态不重复后缀；空串/null 原样）。包可见=单测直验面。 */
    public static String withYuan(String t) {
        if (t != null && !t.isEmpty() && Character.isDigit(t.charAt(t.length() - 1))) {
            return t + "元";
        }
        return t;
    }

    private static String safe(JsonNode value) {
        return value == null || value.isNull() ? "" : value.asText();
    }
}
