package com.travel.common.util;

import java.util.List;
import java.util.regex.Pattern;

/**
 * 提示词过滤纯函数单源（BW-1 / E-116）。方法体自 ChatBudgetStep 逐行搬运
 * （sanitizeComposed :129-145 与 buildPatterns :100-104），禁新写规则。
 *
 * <p>never ADD：消毒只移除危险内容（危险短语删匹配段、控制字符丢弃），
 * 禁围栏/禁分隔符/禁改原文格式；输出长度恒 &lt;= 输入（结构性保证）。</p>
 */
public final class PromptSanitizers {

    private PromptSanitizers() {
    }

    /** 词面量正则编译（Pattern.quote 字面量编译防元字符注入 + CASE_INSENSITIVE）。 */
    public static List<Pattern> buildPatterns(List<String> keywords) {
        return keywords.stream()
                .map(k -> Pattern.compile(Pattern.quote(k), Pattern.CASE_INSENSITIVE))
                .toList();
    }

    /** 消毒本体：控制字符丢弃（保留 tab/LF/CR）+ 危险短语大小写不敏感整段移除。 */
    public static String sanitize(String raw, List<Pattern> patterns) {
        if (raw == null || raw.isEmpty()) {
            return raw;
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\t' || c == '\n' || c == '\r' || (c >= 0x20 && c != 0x7F)) {
                sb.append(c);
            }
        }
        String out = sb.toString();
        for (Pattern pattern : patterns) {
            out = pattern.matcher(out).replaceAll("");
        }
        return out;
    }
}
