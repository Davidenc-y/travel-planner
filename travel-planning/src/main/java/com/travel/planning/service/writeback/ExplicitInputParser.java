package com.travel.planning.service.writeback;


import com.travel.common.prompt.Markers;
import com.travel.planning.service.ItineraryWritebackProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.math.BigDecimal;

/**
 * 回写确定性解析器：自 ArtifactSyncAdapter 原样迁出（重构 R1.1），行为与文案零变更。
 *
 * <p>无状态纯解析（词表/正则单源仍为 {@link ItineraryWritebackProperties}，M18-2），
 * 供 ArtifactSyncAdapter 构造器注入调用。</p>
 */
@Slf4j
@Component
public class ExplicitInputParser {

    /** M28-3：routePlan 首日日期提取（start_date 约束列） */
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper =
            new com.fasterxml.jackson.databind.ObjectMapper();

    /** M18-2：解析词表/算法迁 ItineraryWritebackProperties（CH-A3 起 yml 单源，码内默认已删） */
    private final ItineraryWritebackProperties parseProps;

    /** CH-A3（H6/E-148）：party 规范值映射经 ChatWordLists 注入读取（原 PreferenceVocabulary.PARTY_CANONICAL 已删） */
    private final com.travel.common.config.ChatWordLists chatWordLists;

    public ExplicitInputParser(ItineraryWritebackProperties parseProps,
                               com.travel.common.config.ChatWordLists chatWordLists) {
        this.parseProps = parseProps;
        this.chatWordLists = chatWordLists;
    }

    /**
     * M28-11：从 composed 组装文本提取"用户显式输入"（供确定性解析）。
     *
     * <p>取两段：①【本轮偏好约束】段（用户显式标签，如"- 同行人:家庭"——显式
     * 设置应被行程列记录）；②【当前问题】尾段（用户原始消息，右边界为
     * 【当前日期】行——与 PlanningHeuristics 同一契约）。两段均无标记时
     * 回退全文（保守，兼容非组装调用方如单测直传短文本）。</p>
     */
    public static String extractExplicitInput(String composed) {
        if (composed == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        int prefIdx = composed.indexOf(Markers.PREFERENCE_TAGS);
        if (prefIdx >= 0) {
            sb.append(composed, prefIdx, nextMarkerEnd(composed, prefIdx)).append('\n');
        }
        int qIdx = composed.lastIndexOf(Markers.CURRENT_QUESTION);
        if (qIdx >= 0) {
            String tail = composed.substring(qIdx + Markers.CURRENT_QUESTION.length());
            int dateIdx = tail.indexOf(Markers.CURRENT_DATE);
            if (dateIdx >= 0) {
                tail = tail.substring(0, dateIdx);
            }
            sb.append(tail.trim());
        }
        String extracted = sb.toString().trim();
        return extracted.isEmpty() ? composed : extracted;
    }

    /**
     * CY 追加轮（2026-12-15）：只取【当前问题】尾段=用户本轮原话（右边界同 {@link #extractExplicitInput}）。
     * 无标记返回 null（调用方回退既有口径）。用途：新建行程的目的地必须先看用户本轮原话——
     * 实弹：锚定青岛的会话里说“再规划一个西安2日游”，偏好约束段带着锚定城的“青岛”，
     * 而城市最长匹配并列时按清单顺序取胜（青岛排在西安前），行程被存成“青岛2日游”（内容却是西安的）。
     */
    public static String extractCurrentQuestion(String composed) {
        if (composed == null) {
            return null;
        }
        int qIdx = composed.lastIndexOf(Markers.CURRENT_QUESTION);
        if (qIdx < 0) {
            return null;
        }
        String tail = composed.substring(qIdx + Markers.CURRENT_QUESTION.length());
        int dateIdx = tail.indexOf(Markers.CURRENT_DATE);
        if (dateIdx >= 0) {
            tail = tail.substring(0, dateIdx);
        }
        tail = tail.trim();
        return tail.isEmpty() ? null : tail;
    }

    /** 偏好约束段的右边界：下一个行首"【"标记或文本末尾。 */
    private static int nextMarkerEnd(String composed, int from) {
        int idx = composed.indexOf("\n【", from);
        return idx < 0 ? composed.length() : idx;
    }

    /**
     * M28-9：从用户输入解析同行人（CH-A3：词表经 ChatWordLists 读 application-chat.yml
     * fact.party-canonical 单源——planning 依赖 chat-domain jar，无反向依赖）。未提及返回 null（不臆造）。
     * M28-11：多词命中取<b>位置最靠后</b>者=最新口径（同 budgetNumberOf 思路，
     * "之前是家庭，现在改成情侣"→情侣；旧实现按词表顺序家庭恒先命中）。
     */
    public String parseParty(String input) {
        if (input == null || input.isBlank()) {
            return null;
        }
        String best = null;
        int bestEnd = -1;
        for (Map.Entry<String, String> e : chatWordLists.getFact().getPartyCanonical().entrySet()) {
            int idx = input.indexOf(e.getKey());
            if (idx >= 0) {
                int end = idx + e.getKey().length();
                if (end > bestEnd) {
                    bestEnd = end;
                    best = e.getValue();
                }
            }
        }
        return best;
    }

    /**
     * M28-12：从用户显式输入解析兴趣（词表与前端 INTEREST_OPTIONS 同款：文化/自然/
     * 美食/购物/亲子/休闲；"历史/爬山"等画像词不在此列，不臆造映射）。未提及返回 null。
     */
    public List<String> parseInterests(String input) { // CL-C3：static→instance（chatWordLists 注入面）
        if (input == null || input.isBlank()) {
            return null;
        }
        List<String> hits = new java.util.ArrayList<>();
        List<String> words = chatWordLists == null ? java.util.List.of() : chatWordLists.getInterestWords();
        for (String interest : words) {
            if (input.contains(interest) && !hits.contains(interest)) {
                hits.add(interest);
            }
        }
        return hits.isEmpty() ? null : hits;
    }

    /**
     * M28-3：从 routePlan JSON 提取首日出发日期（yyyy-MM-dd）。
     * 兼容根级 days 与 routePlan.days 两种形态；日期非法/缺失返回 null（不覆盖）。
     */
    public String extractStartDate(String routePlanJson) {
        if (routePlanJson == null || routePlanJson.isBlank()) {
            return null;
        }
        try {
            com.fasterxml.jackson.databind.JsonNode root = objectMapper.readTree(routePlanJson);
            com.fasterxml.jackson.databind.JsonNode days = root.path("days");
            if (!days.isArray() || days.isEmpty()) {
                days = root.path("routePlan").path("days");
            }
            if (days.isArray() && !days.isEmpty()) {
                String date = days.get(0).path("date").asText(null);
                if (date != null && date.length() >= 10) {
                    return java.time.LocalDate.parse(date.trim().substring(0, 10)).toString();
                }
            }
        } catch (Exception e) {
            log.debug("[ItineraryWriteback] routePlan 首日日期解析降级: {}", e.getMessage());
        }
        return null;
    }

    /**
     * CN-B2a：days 权威源=生成内容 days 数组长度（E-173）。
     * 兼容根级 days 与 routePlan.days 两形态（与 extractStartDate 同口径——预检适配）；
     * 空/非数组/解析异常返回 -1（调用方按 >0 判定回退用户输入正则面；空数组返回 0 亦非主源）。
     */
    public int parseDaysFromRoutePlan(String routePlanJson) {
        if (routePlanJson == null || routePlanJson.isBlank()) {
            return -1;
        }
        try {
            com.fasterxml.jackson.databind.JsonNode root = objectMapper.readTree(routePlanJson);
            com.fasterxml.jackson.databind.JsonNode days = root.path("days");
            if (!days.isArray()) {
                days = root.path("routePlan").path("days");
            }
            return days.isArray() ? days.size() : -1;
        } catch (Exception e) {
            log.debug("[ItineraryWriteback] routePlan days 长度解析降级: {}", e.getMessage());
            return -1;
        }
    }

    public Integer parseDays(String input) {
        return parseProps.parseDays(input);
    }

    public String parseDestination(String input) {
        return parseProps.parseDestination(input);
    }

    /**
     * CN-B2b：目的地白名单主源（E-173 同族：白名单优先、正则兜底）——对 ChatWordLists
     * 注入的 fact.cities 全量做最长命中扫描。命中返回城市名；未命中返回 null（调用方
     * 回退 parseDestination 正则面）。不受 cityNameMaxLen 约束（该键仅约束兜底路径）。
     * 剥后缀口径（预检适配③）：市/地区 结尾剥除归一；盟为专名组成部分保留
     * （锡林郭勒盟/兴安盟/阿拉善盟——与方案钉死样例"锡林郭勒盟5日游→锡林郭勒盟"一致）。
     */
    public String parseDestinationWhitelist(String input) {
        if (input == null || input.isBlank()) {
            return null;
        }
        // CX-F7b：匹配段=单原语（统一别名∪清单城键集——原 cities 单集=别名识别面扩围登记；
        // 归一/blocklist 新增面登记）。防御 normalize 尾随（cities 载体含后缀形态的兜底，原同款）。
        String best = chatWordLists == null ? null
                : com.travel.common.util.CityNames.resolveCity(
                        input, chatWordLists.cityAliasMap(),
                        chatWordLists.getFact().getCities(),
                        com.travel.common.util.CityNames.blocklist());
        if (best != null) {
            return com.travel.common.util.CityNames.normalize(best);
        }
        if (best == null) {
            return null;
        }
        // CX-F7a：后缀剥离单入口（原手写地区/市两段=normalize 全后缀族+盟保留+≥2 字余量；
        // 迁移语义差=1 字余量不再剥，登记）
        return com.travel.common.util.CityNames.normalize(best);
    }

    public BigDecimal parseBudget(String input) {
        return parseProps.parseBudget(input);
    }

}
