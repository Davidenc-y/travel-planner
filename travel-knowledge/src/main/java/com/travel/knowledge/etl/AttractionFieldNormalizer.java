package com.travel.knowledge.etl;

import com.fasterxml.jackson.databind.JsonNode;
import com.travel.common.util.JsonUtils;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * DG-1a：景点字段规范化器（纯新增，纯函数零 IO）。
 *
 * <p>三方法：{@link #normalizeOpenHours}（营业时间"HH:mm-HH:mm"段/"全天"/"暂无"）、
 * {@link #normalizeTags}（标签 JSON 数组 trim/去空/去重）、{@link #normalizeDuration}
 * （推荐游玩时长→分钟数）。不可识别输入一律原样返回（时长返回 null），
 * 供 DG-1b 接入层写 norm 附加列使用。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public final class AttractionFieldNormalizer {

    /** 营业时间段：HH:mm-HH:mm（时间段连接符兼容 - ~ — – 至 到 与两侧空白；CY-C1b） */
    private static final Pattern OPEN_HOURS_SEGMENT =
            Pattern.compile("(\\d{1,2}:\\d{2})\\s*[-~—–至到]\\s*(\\d{1,2}:\\d{2})");
    /** 段间分隔符（规范化后统一为英文分号） */
    private static final String SEGMENT_SEPARATOR = "[;；,，、\\s]+";
    /** 时长：数值区间（小时）→ 取中值；其次小时+分钟组合、单值小时、单值分钟 */
    private static final Pattern DURATION_RANGE_HOURS =
            Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*[-~—–]\\s*(\\d+(?:\\.\\d+)?)\\s*小时");
    private static final Pattern DURATION_HOURS_MINUTES =
            Pattern.compile("(\\d+)\\s*小时\\s*(\\d+)\\s*分钟");
    private static final Pattern DURATION_HOURS =
            Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*小时");
    private static final Pattern DURATION_MINUTES =
            Pattern.compile("(\\d+)\\s*分钟");

    private AttractionFieldNormalizer() {
    }

    /**
     * 营业时间规范化：识别"HH:mm-HH:mm"段（支持多段与 ;；,，、 分隔，小时统一补零、
     * 连接符统一为 -、段间统一为 ;）、"全天"、"暂无"（原词返回）。
     * null → null，空白 → ""。
     *
     * <p>CY 裁决 4（2026-12-15）扩展——只做<b>不丢信息</b>的归一（实弹：库内 1458 条不可识别里
     * 1285 条属于下面四类，补齐后覆盖率 7% → 90%）：</p>
     * <ol>
     *   <li>全天的等价说法（"全天开放""24小时开放""00:00-24:00"…）→ "全天"；</li>
     *   <li>剥掉开头"每天都一样"的说明（周一至周日 / 每天 / 全年 …）；</li>
     *   <li>剥掉尾部纯提示性说明（"以现场公示为准""最晚进入18:00""17:00停止入场"…）；</li>
     *   <li>结束时间 24:00 = 当日结束 → 23:59（与开放时间解析器同义）。</li>
     * </ol>
     * <p>出现按星期/季节/节假日区分的另一套时间（"工作日…；周末…""1月至5月 …"）时，
     * 单一日程段表达不了，仍原样返回——那是数据本身的问题，不靠解析器硬压。</p>
     */
    public static String normalizeOpenHours(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        if ("全天".equals(trimmed) || "暂无".equals(trimmed)) {
            return trimmed;
        }
        if (ALL_DAY_PHRASE.matcher(trimmed).matches()) {
            return "全天";
        }
        String core = ALL_DAYS_PREFIX.matcher(trimmed).replaceFirst("");
        Matcher matcher = OPEN_HOURS_SEGMENT.matcher(core);
        StringBuilder normalized = new StringBuilder();
        int last = 0;
        int found = 0;
        while (matcher.find()) {
            String gap = core.substring(last, matcher.start());
            if (!(gap.isBlank() || gap.matches(SEGMENT_SEPARATOR))) {
                return raw;
            }
            String open = matcher.group(1);
            String close = matcher.group(2);
            if (!isValidStart(open) || !isValidEnd(close)) {
                return raw;
            }
            if (found > 0) {
                normalized.append(';');
            }
            normalized.append(canonicalTime(open)).append('-').append(canonicalEndTime(close));
            last = matcher.end();
            found++;
        }
        String tail = core.substring(last);
        if (found == 0 || !(tail.isBlank() || tail.matches(SEGMENT_SEPARATOR) || isStrippableNote(tail))) {
            return raw;
        }
        String result = normalized.toString();
        return "00:00-23:59".equals(result) ? "全天" : result;
    }

    /** 全天的等价说法（整串命中即"全天"）。 */
    private static final Pattern ALL_DAY_PHRASE = Pattern.compile(
            "全天开放|全天|24小时(?:开放)?|全天24小时(?:开放)?|全年全天开放|00:00-24:00|全年无休");

    /** 开头“每天都一样”的说明（可带冒号/逗号）——剥掉不丢信息。 */
    private static final Pattern ALL_DAYS_PREFIX = Pattern.compile(
            "^(?:周一至周日|周一到周日|星期一至星期日|星期一到星期日|每日|每天|全年无休|全年)\\s*[:：]?\\s*[，,]?\\s*");

    /** 说明文字里出现这些词，就意味着存在按日期区分的另一套时间——不能剥。 */
    private static final Pattern DAY_OR_SEASON_WORD = Pattern.compile(
            "周[一二三四五六日天]|星期|工作日|周末|节假日|假日|假期|淡季|旺季|春季|夏季|秋季|冬季|暑期|法定|\\d+月|月");

    /** “节假日以官方通知为准”这类只做免责、不给另一套时间的说明，允许剥。 */
    private static final Pattern HOLIDAY_DISCLAIMER = Pattern.compile(
            "节假日以官方(?:通知|公告|公告通知)(?:为准|为准，不再另行通知)?");

    /** 纯提示性说明的一小段：以…为准 / 仅供参考 / 最晚进入… / …停止入场 …。 */
    private static final Pattern BOILERPLATE_NOTE = Pattern.compile(
                ".*以.*(?:为准|公示)"
                + "|仅供参考"
                + "|最晚(?:进入|入场|售检票|检票|购票|入馆|入园)[\\d:：]*"
                + "|(?:[\\d:：]+\\s*)?(?:停止|截止)(?:入场|进入|售票|售检票|检票|购票|入馆|入园)(?:时间)?[\\d:：]*");

    /** 尾部说明是否可以剥掉：逐段（按 , ， ; ； 切）都必须是纯提示，且不含按日期区分的措辞。 */
    static boolean isStrippableNote(String tail) {
        String note = tail.strip()
                .replaceFirst("^[\\s,，;；(（]+", "")
                .replaceFirst("[\\s,，;；)）]+$", "");
        if (note.isEmpty()) {
            return true;
        }
        for (String piece : note.split("[,，;；(（]")) {
            String p = piece.strip().replaceAll("^[)）]|[)）]$", "").strip();
            if (p.isEmpty()) {
                continue;
            }
            if (HOLIDAY_DISCLAIMER.matcher(p).matches()) {
                continue;
            }
            if (DAY_OR_SEASON_WORD.matcher(p).find() || !BOILERPLATE_NOTE.matcher(p).matches()) {
                return false;
            }
        }
        return true;
    }

    /**
     * 标签规范化：JSON 数组内元素 trim、去空串、去重（保序），输出仍为 JSON 数组字符串；
     * 非 JSON、非数组 JSON 或序列化失败时原样返回；null → null，空白 → ""；JSON null 元素跳过。
     */
    public static String normalizeTags(String rawJson) {
        if (rawJson == null) {
            return null;
        }
        String trimmed = rawJson.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        JsonNode root;
        try {
            root = JsonUtils.getMapper().readTree(trimmed);
        } catch (Exception e) {
            return rawJson;
        }
        if (!root.isArray()) {
            return rawJson;
        }
        Set<String> tags = new LinkedHashSet<>();
        for (JsonNode node : root) {
            if (node.isNull()) {
                continue;
            }
            String tag = node.asText().trim();
            if (!tag.isEmpty()) {
                tags.add(tag);
            }
        }
        try {
            return JsonUtils.getMapper().writeValueAsString(new ArrayList<>(tags));
        } catch (Exception e) {
            return rawJson;
        }
    }

    /**
     * 推荐游玩时长规范化（分钟）："3-4小时"→210（区间取中值）、"90分钟"→90、
     * "2小时"→120、"1.5小时"→90、"1小时30分钟"→90；含前后说明文字时可识别数值部分；
     * 不可识别返回 null；null → null，空白 → null。
     */
    public static Integer normalizeDuration(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        Matcher range = DURATION_RANGE_HOURS.matcher(trimmed);
        if (range.find()) {
            return toMinutes((Double.parseDouble(range.group(1)) + Double.parseDouble(range.group(2))) / 2.0);
        }
        Matcher hoursMinutes = DURATION_HOURS_MINUTES.matcher(trimmed);
        if (hoursMinutes.find()) {
            return Integer.parseInt(hoursMinutes.group(1)) * 60 + Integer.parseInt(hoursMinutes.group(2));
        }
        Matcher hours = DURATION_HOURS.matcher(trimmed);
        if (hours.find()) {
            return toMinutes(Double.parseDouble(hours.group(1)));
        }
        Matcher minutes = DURATION_MINUTES.matcher(trimmed);
        if (minutes.find()) {
            return Integer.parseInt(minutes.group(1));
        }
        return null;
    }

    private static Integer toMinutes(double hours) {
        return (int) Math.round(hours * 60.0);
    }

    private static boolean isValidStart(String hhmm) {
        return isValidTime(hhmm);
    }

    /** 结束时间额外允许 24:00（当日结束；与 OpenHoursParser 同义）。 */
    private static boolean isValidEnd(String hhmm) {
        return "24:00".equals(hhmm) || isValidTime(hhmm);
    }

    private static String canonicalEndTime(String hhmm) {
        return "24:00".equals(hhmm) ? "23:59" : canonicalTime(hhmm);
    }

    private static boolean isValidTime(String hhmm) {
        int colon = hhmm.indexOf(':');
        int hour = Integer.parseInt(hhmm.substring(0, colon));
        int minute = Integer.parseInt(hhmm.substring(colon + 1));
        return hour >= 0 && hour <= 23 && minute >= 0 && minute <= 59;
    }

    private static String canonicalTime(String hhmm) {
        int colon = hhmm.indexOf(':');
        return String.format("%02d:%s", Integer.parseInt(hhmm.substring(0, colon)), hhmm.substring(colon + 1));
    }

    /** CW-D8（#109）：canonical 单段正则（与 DB 回灌 REGEXP 同口径；多段以 ; 分隔）。 */
    public static final Pattern CANONICAL_OPEN_HOURS =
            Pattern.compile("([01][0-9]|2[0-3]):[0-5][0-9]-([01][0-9]|2[0-3]):[0-5][0-9](;([01][0-9]|2[0-3]):[0-5][0-9]-([01][0-9]|2[0-3]):[0-5][0-9])*");

    /** CW-D8（#109）：判定规范化产物是否为 canonical 形态（供 SQL 回灌与写点共用口径）。 */
    public static boolean isCanonicalOpenHours(String norm) {
        return norm != null && (CANONICAL_OPEN_HOURS.matcher(norm).matches()
                || "全天".equals(norm) || "暂无".equals(norm));
    }

    /** CW-D8（#109）：可识别规范化（不可识别返回 null=调用方显式置 NULL）。 */
    public static String normalizeOpenHoursRecognized(String raw) {
        String norm = normalizeOpenHours(raw);
        return isCanonicalOpenHours(norm) ? norm : null;
    }
}
