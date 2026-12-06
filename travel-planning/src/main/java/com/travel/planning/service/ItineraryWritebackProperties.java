package com.travel.planning.service;

import org.springframework.validation.annotation.Validated;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;

import com.travel.planning.service.export.ArtifactSyncAdapter;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * M18-2：聊天建行程/REFINE 回写的确定性解析词表（travel.itinerary-writeback.parse.*）。
 *
 * <p>此前 6 个正则与城市脏词黑名单（补丁式增长词表）硬编码于
 * {@code ArtifactSyncAdapter}；本类 yml 单源（planning application.yml），
 * 值与原代码字面量逐字一致（行为等价红线）。</p>
 */
@Data
@Component
@ConfigurationProperties(prefix = "travel.itinerary-writeback.parse")
@Validated
public class ItineraryWritebackProperties {

    /**
     * M18-2：解析词表六正则+脏词黑名单——E-148（CH-A3/v2.0.9.30）：yml 单源
     * （planning application.yml {@code travel.itinerary-writeback.parse.*}），
     * 码内默认已删+@NotBlank/@NotEmpty fail-fast（缺键启动即断，禁静默空词表面）。
     * 值与原代码字面量逐字一致（行为等价红线）。
     */

    /** 天数（数字）：(\d{1,2})\s*(?:日游|天) */
    @NotBlank
    private String daysDigit;

    /** 天数（中文数字） */
    @NotBlank
    private String daysCn;

    /** 目的地：规划式（规划/安排/推荐/设计…N日游）；可选消耗"修饰语+的"（如"轻松休闲的北京"），捕获组只取纯城市名（实弹 2026-09-10：7 字捕获被 cityNameMaxLen=4 拒绝致行程创建被跳过） */
    @NotBlank
    private String destPlan;

    /** 目的地：去向式（去/到…玩/旅游…） */
    @NotBlank
    private String destGo;

    /** 目的地：句首式（成都3日游；含"修饰语+的"前缀消耗，与 destPlan 同口径） */
    @NotBlank
    private String destLeading;

    /** 预算 */
    @NotBlank
    private String budget;

    /** 城市名脏词黑名单（normalizeCity 过滤补丁词表；11 脏词） */
    @NotEmpty
    private List<String> cityBlocklist;

    /** 城市名长度区间（含） */
    @Min(1) private int cityNameMinLen = 2;
    @Min(1) private int cityNameMaxLen = 4;

    /** CW-B3（#139）：写回证据模式（legacy=仅显式行程/修改词；additive-delta=地点名词×增量词且候选有新增）。 */
    private String writebackEvidenceMode = "legacy";
    /** CW-B3：写回证据地点名词表（普通业务词，非守卫词表）。 */
    private List<String> writebackEvidencePlaceWords = List.of(
            "景点", "地方", "附近", "周边", "公园", "博物馆", "寺", "湖", "山", "街", "路", "区", "广场", "园");
    /** CW-B3：写回证据增量推荐词表（普通业务词，非守卫词表）。 */
    private List<String> writebackEvidenceAdditiveWords = List.of(
            "再", "多", "推荐", "补充", "几个", "一些", "还", "其他", "适合", "好玩");

    // ---------------- 解析器（M18-2：词表与算法同处，供回写/天气注入共用） ----------------

    private transient java.util.regex.Pattern pDaysDigit;
    private transient java.util.regex.Pattern pDaysCn;
    private transient java.util.regex.Pattern pDestPlan;
    private transient java.util.regex.Pattern pDestGo;
    private transient java.util.regex.Pattern pDestLeading;
    private transient java.util.regex.Pattern pBudget;
    private transient boolean compiled;

    /** 绑定完成后编译正则（非法配置快速失败；直构场景懒编译兜底）。 */
    @jakarta.annotation.PostConstruct
    public void init() {
        ensureCompiled();
    }

    private synchronized void ensureCompiled() {
        if (compiled) {
            return;
        }
        pDaysDigit = java.util.regex.Pattern.compile(daysDigit);
        pDaysCn = java.util.regex.Pattern.compile(daysCn);
        pDestPlan = java.util.regex.Pattern.compile(destPlan);
        pDestGo = java.util.regex.Pattern.compile(destGo);
        pDestLeading = java.util.regex.Pattern.compile(destLeading);
        pBudget = java.util.regex.Pattern.compile(budget);
        compiled = true;
    }

    /** 天数解析：数字优先，中文数字兜底。 */
    public Integer parseDays(String input) {
        ensureCompiled();
        String question = currentQuestion(input);
        if (question == null) {
            return null;
        }
        java.util.regex.Matcher m = pDaysDigit.matcher(question);
        if (m.find()) {
            return Integer.parseInt(m.group(1));
        }
        java.util.regex.Matcher cn = pDaysCn.matcher(question);
        if (cn.find()) {
            return chineseNumber(cn.group(1));
        }
        return null;
    }

    /** 目的地解析：规划式 → 去向式 → 句首式；均过城市归一。 */
    public String parseDestination(String input) {
        ensureCompiled();
        String question = currentQuestion(input);
        if (question == null || question.isBlank()) {
            return null;
        }
        java.util.regex.Matcher plan = pDestPlan.matcher(question);
        if (plan.find()) {
            return normalizeCity(plan.group(1));
        }
        java.util.regex.Matcher go = pDestGo.matcher(question);
        if (go.find()) {
            return normalizeCity(go.group(1));
        }
        java.util.regex.Matcher leading = pDestLeading.matcher(question.trim());
        if (leading.find()) {
            return normalizeCity(leading.group(1));
        }
        return null;
    }

    /** 预算解析。 */
    public java.math.BigDecimal parseBudget(String input) {
        ensureCompiled();
        String question = currentQuestion(input);
        if (question == null) {
            return null;
        }
        java.util.regex.Matcher m = pBudget.matcher(question);
        if (m.find()) {
            try {
                return new java.math.BigDecimal(m.group(1));
            } catch (NumberFormatException ignored) {
                // 非法数字忽略
            }
        }
        return null;
    }

    /** 从完整 composed 上下文中截取"【当前问题】"之后的用户原始问题。 */
    private String currentQuestion(String input) {
        if (input == null) {
            return null;
        }
        String marker = com.travel.common.prompt.Markers.CURRENT_QUESTION;
        int idx = input.lastIndexOf(marker);
        String question = idx >= 0 ? input.substring(idx + marker.length()) : input;
        return question.trim();
    }

    private String normalizeCity(String city) {
        // CX-F7a：后缀剥离单入口（原手写"市"单后缀=normalize 全后缀族+盟保留；≥2 字余量同款）
        String c = com.travel.common.util.CityNames.normalize(city == null ? "" : city.trim());
        if (c.isEmpty() || c.length() < cityNameMinLen || c.length() > cityNameMaxLen) {
            return null;
        }
        for (String block : cityBlocklist) {
            if (c.contains(block)) {
                return null;
            }
        }
        return c;
    }

    private static Integer chineseNumber(String cn) {
        char[] chars = cn.toCharArray();
        int sum = 0;
        for (char ch : chars) {
            int v = switch (ch) {
                case '一' -> 1;
                case '二', '两' -> 2;
                case '三' -> 3;
                case '四' -> 4;
                case '五' -> 5;
                case '六' -> 6;
                case '七' -> 7;
                case '八' -> 8;
                case '九' -> 9;
                case '十' -> 10;
                default -> -1;
            };
            if (v < 0) {
                return null;
            }
            sum += v;
        }
        return sum;
    }
}
