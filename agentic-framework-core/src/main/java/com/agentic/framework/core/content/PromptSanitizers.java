package com.agentic.framework.core.content;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Prompt 消毒纯函数单源（BZ-1a 直迁；CA-1a 匹配副本 NFKC 对齐）。
 *
 * <p>never ADD：消毒只移除危险内容（危险短语删匹配段、控制字符丢弃），
 * 禁围栏/禁分隔符/禁改原文格式；输出长度恒 &lt;= 输入（结构性保证）。</p>
 *
 * <p>CA-1a 匹配副本对齐：危险短语匹配在逐字符 NFKC 归一视图上执行
 * （全角/兼容伪装形态折叠为标准形参与词表比对），命中区间经偏移映射回原文，
 * 删除动作恒作用于原文（归一视图只用于定位，绝不外泄）；纯 ASCII 输入走
 * 快路径（零归一构建零额外分配，与归一前实现逐字节等价）。</p>
 *
 * <p>中立性：纯静态工具，零 Spring 注解、零业务词表零业务键——词表一律由调用方注入。</p>
 */
public final class PromptSanitizers {

    private PromptSanitizers() {
    }

    /** CT-H1②：全控制字符剥离（语义=业务 sanitizeEmbedded 内段逐字——含 tab/LF/CR 全剥，
     *  与 sanitize 保留三符形态刻意分歧=两面语义不同载；长度上限语义留调用侧） */
    public static String stripControlChars(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (!Character.isISOControl(c)) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** 词面量正则编译（Pattern.quote 字面量编译防元字符注入 + CASE_INSENSITIVE；
     * CB-1c：空串词项源头掐断——quote("") 产生零长匹配=NFKC 偏移映射 AIOOBE 的唯一触发前提）。 */
    public static List<Pattern> buildPatterns(List<String> keywords) {
        return keywords.stream()
                .filter(k -> !k.isBlank())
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
        if (isAsciiOnly(out)) {
            String result = out;
            for (Pattern pattern : patterns) {
                result = pattern.matcher(result).replaceAll("");
            }
            return result;
        }
        return deleteMatchesOnOriginal(out, patterns);
    }

    private static boolean isAsciiOnly(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) >= 0x80) {
                return false;
            }
        }
        return true;
    }

    /**
     * NFKC 匹配视图路径：逐字符归一构建视图 norm 与偏移数组 offsets
     * （norm 第 j 字符来自 out 第 offsets[j] 字符；单字符可展开为多字符，
     * offsets 单调不减）；全部正则在 norm 上匹配，命中区间映射回 out 区间
     * 后并集删除——删除只作用于 out，多模式命中互不放大也不互相遮挡。
     */
    private static String deleteMatchesOnOriginal(String out, List<Pattern> patterns) {
        StringBuilder normBuilder = new StringBuilder(out.length());
        List<Integer> offsets = new ArrayList<>(out.length());
        for (int i = 0; i < out.length(); i++) {
            String piece = Normalizer.normalize(String.valueOf(out.charAt(i)), Normalizer.Form.NFKC);
            for (int j = 0; j < piece.length(); j++) {
                normBuilder.append(piece.charAt(j));
                offsets.add(i);
            }
        }
        String norm = normBuilder.toString();
        int[] map = new int[offsets.size()];
        for (int j = 0; j < map.length; j++) {
            map[j] = offsets.get(j);
        }
        boolean[] delete = new boolean[out.length()];
        boolean anyHit = false;
        for (Pattern pattern : patterns) {
            Matcher matcher = pattern.matcher(norm);
            while (matcher.find()) {
                if (matcher.end() <= matcher.start()) {
                    // CB-1c 骨架守卫（R2-2 第二道防线）：零长匹配无原文区间可删——
                    // 正常路径已被 buildPatterns 空词 filter 源头掐断，此处防未来绕过 buildPatterns
                    // 直传 patterns 的调用面（零长命中取 map[end-1] 即 AIOOBE）
                    continue;
                }
                int from = map[matcher.start()];
                int to = map[matcher.end() - 1] + 1;
                for (int k = from; k < to; k++) {
                    delete[k] = true;
                }
                anyHit = true;
            }
        }
        if (!anyHit) {
            return out;
        }
        StringBuilder result = new StringBuilder(out.length());
        for (int i = 0; i < out.length(); i++) {
            if (!delete[i]) {
                result.append(out.charAt(i));
            }
        }
        return result.toString();
    }
}
