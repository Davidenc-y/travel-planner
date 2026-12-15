package com.travel.domain.agent.preference;

import com.travel.common.config.ChatWordLists;
import com.travel.common.prompt.Markers;
import com.travel.common.util.JsonUtils;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.agentic.framework.trace.core.TraceContext;

import java.util.List;

/**
 * 出行风格“不臆测”的确定性守卫（CY 追加轮，裁决 3 的最后一段；2026-12-15）。
 *
 * <p>画像默认值与行程回写这两处数据来源已经去掉，但偏好分析模型在画像没有风格时仍会自己填一个
 * COMFORT（真实环境全新用户 3 轮里 1 轮）——提示词禁不住。这里在偏好产物进入下游之前做确定性判定：
 * 用户画像里没有“出行风格”、用户本轮也没有说出任何风格词，就把模型给的 travelStyle 置空。
 * 只做减法（只把风格改成 null），不改其它字段；输入不是 JSON 对象时原样返回。</p>
 *
 * <p>“用户说过”的取材面=组装输入里画像段与候选景点段以外的文字：画像段按 {@link Markers#USER_PROFILE}
 * 起到下一个“【”标记止，候选段按 {@link Markers#ATTRACTION_CANDIDATES} 起到末尾止。</p>
 */
public final class TravelStyleGuard {

    private TravelStyleGuard() {
    }

    /** @return 守卫后的偏好 JSON（原样或 travelStyle 置空后的版本）；入参任一为空或词表缺失=原样返回 */
    public static String stripFabricatedStyle(String preferenceJson, String composedInput, ChatWordLists wordLists) {
        if (preferenceJson == null || preferenceJson.isBlank() || composedInput == null || wordLists == null) {
            return preferenceJson;
        }
        List<String> styleWords = wordLists.getFact() == null ? null : wordLists.getFact().getStylePatterns();
        if (styleWords == null || styleWords.isEmpty()) {
            return preferenceJson;
        }
        try {
            var root = JsonUtils.getMapper().readTree(preferenceJson.trim());
            if (!(root instanceof ObjectNode node) || !node.has("travelStyle")) {
                return preferenceJson;
            }
            var style = node.get("travelStyle");
            boolean blankStyle = style == null || style.isNull()
                    || (style.isTextual() && (style.asText().isBlank() || "null".equals(style.asText().trim())));
            if (blankStyle || userHasStyle(composedInput, styleWords)) {
                return preferenceJson;
            }
            node.put("travelStyle", (String) null);
            if (TraceContext.active()) {
                TraceContext.current().attribute("pref.style_stripped", "true");
            }
            return JsonUtils.getMapper().writeValueAsString(node);
        } catch (Exception e) {
            return preferenceJson;
        }
    }

    /** 画像里有风格，或画像段/候选段以外的文字出现了风格词。 */
    static boolean userHasStyle(String composedInput, List<String> styleWords) {
        int candidatesAt = composedInput.indexOf(Markers.ATTRACTION_CANDIDATES);
        String head = candidatesAt >= 0 ? composedInput.substring(0, candidatesAt) : composedInput;
        int profileAt = head.indexOf(Markers.USER_PROFILE);
        if (profileAt >= 0) {
            int next = head.indexOf("【", profileAt + Markers.USER_PROFILE.length());
            String profilePart = next > profileAt ? head.substring(profileAt, next) : head.substring(profileAt);
            if (profilePart.contains("出行风格：")) {
                return true;
            }
            String userPart = (profileAt > 0 ? head.substring(0, profileAt) : "")
                    + (next > profileAt ? head.substring(next) : "");
            return containsAny(userPart, styleWords);
        }
        return head.contains("出行风格：") || containsAny(head, styleWords);
    }

    private static boolean containsAny(String text, List<String> words) {
        for (String w : words) {
            if (w != null && !w.isBlank() && text.contains(w)) {
                return true;
            }
        }
        return false;
    }
}
