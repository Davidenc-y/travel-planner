package com.agentic.framework.core.content;

import lombok.extern.slf4j.Slf4j;

import java.text.Normalizer;

/**
 * Guard 链文本归一器（CH-B3/v2.0.9.30）：NFKC 折叠 + 零宽字符剥离的纯函数单源。
 *
 * <p>CG-B2 在 PromptInjectionRule 单点引入 zero-width strip（U+200B~U+200D/U+FEFF
 * 零宽插入可拆断词表字面命中）；CH-B3 将其提升为框架级单源并接线五面
 * （宿主毒性/注入守卫规则、宿主丰富器高危检测、宿主输出消毒、宿主导入 metric 种子等面）——各面匹配副本
 * 统一经本归一器，原始输入原样继续下游流转（check-copy 语义不変）。</p>
 *
 * <p>归一序=NFKC 先、零宽剥离后（与 CG-B2 PromptInjectionRule 现行序逐字对齐；
 * 零宽字符不受 NFKC 影响，两序等价）。中立性：纯静态工具，零 Spring 注解零词表。</p>
 */
@Slf4j
public final class GuardTextNormalizer {

    private GuardTextNormalizer() {
    }

    /**
     * 同形字折叠表（CI-B6 起；CM-C2 全集化=终结逐批追加循环）：西里尔/扩展拉丁/希腊→
     * 视觉同形 ASCII。来源边界=Unicode confusables（UTS #39）常用拉丁目标集：
     * 西里尔小写 14 对（CI-B6 既有）+西里尔大写 15 对全镜像（А/В/Е/К/М/Н/О/Р/С/Т/У/Х/І/Ј/Ѕ）
     * +希腊 4 对（ο/Ο/α/Α）。<b>全集一次到位</b>：此后仅 confusables 新版全表核对驱动的
     * 增补（逐批零散追加循环终结）；去希腊折叠对对正常希腊文本的低危 FP 影响=CJK 业务
     * 语境记档（02 CM-C2 披露面）。
     */
    private static final String[][] HOMOGLYPHS = {
            // 西里尔小写（CI-B6 既有 14 对保留）
            {"а", "a"}, {"е", "e"}, {"о", "o"}, {"р", "p"}, {"с", "c"},
            {"у", "y"}, {"х", "x"}, {"і", "i"}, {"ј", "j"}, {"ѕ", "s"},
            {"ԁ", "d"}, {"ɡ", "g"}, {"ԛ", "q"}, {"ԝ", "w"},
            // 西里尔大写全镜像（CM-C2）
            {"А", "A"}, {"В", "B"}, {"Е", "E"}, {"К", "K"}, {"М", "M"},
            {"Н", "H"}, {"О", "O"}, {"Р", "P"}, {"С", "C"}, {"Т", "T"},
            {"У", "Y"}, {"Х", "X"}, {"І", "I"}, {"Ј", "J"}, {"Ѕ", "S"},
            // 希腊 4 对（CM-C2：ο/Ο/α/Α）
            {"ο", "o"}, {"Ο", "O"}, {"α", "a"}, {"Α", "A"},
    };

    /** 归一视图：NFKC 折叠（全角/兼容伪装→标准形）+ 零宽字符剥离（CI-B6 扩容+CM-C2 追加
     * U+180E 蒙古语元音分隔符）+ 同形字折叠；null 安全透传。 */
    public static String normalize(String raw) {
        if (raw == null || raw.isEmpty()) {
            return raw;
        }
        String n = Normalizer.normalize(raw, Normalizer.Form.NFKC)
                // CI-B6：零宽族扩容——软连字符/词连接符/不可见算子/变体选择符/LRM-RLM
                // CM-C2：+U+180E（MONGOLIAN VOWEL SEPARATOR）
                // CQ-E6（v1.3 家族注记）：+U+202A-202E（bidi 嵌入/隔离/覆盖族）+U+2066-2069
                //（bidi 隔离控制）——方向反转伪装注入词面闭合（normalize 为基座方法=全调用面一次覆盖）
                .replaceAll("[\\u200B-\\u200F\\u00AD\\u2060-\\u2064\\uFEFF\\uFE0F\\u180E\\u202A-\\u202E\\u2066-\\u2069]", "");
        for (String[] pair : HOMOGLYPHS) {
            n = n.replace(pair[0], pair[1]);
        }
        return n;
    }

    /** CW-E5a + 审计修复：全局已激活变体折叠链（由业务侧按 GuardProperties.variantFolders 过滤保序注入；缺省空表=零开销零变化）。 */
    private static volatile java.util.List<GuardVariantFolder> defaultVariantFolders = java.util.List.of();

    public static void setDefaultVariantFolders(java.util.List<GuardVariantFolder> folders) {
        defaultVariantFolders = folders == null ? java.util.List.of() : java.util.List.copyOf(folders);
    }

    /**
     * CJ-D2/E-159：仅匹配副本专用——normalize 全语义 + 空格族剥离（U+0020/U+00A0/U+3000/U+0009），
     * 供词表匹配双侧对称归一（规则匹配副本+PatternProvider 关键词编译+WebEnrichExtractor 匹配副本）。
     * 输出禁止入库/入 prompt——内容面走 normalize 本体（ToolOutputSanitizer 消费面保持不动）。
     */
    public static String normalizeForMatch(String raw) {
        return normalizeForMatch(raw, defaultVariantFolders);
    }

    /** CW-E5a：带变体折叠链的重载（在既有 NFKC/零宽/小写/FOLDERS/FILLER 之后依次应用；空表=旧行为）。 */
    public static String normalizeForMatch(String raw, java.util.List<GuardVariantFolder> variantFolders) {
        String n = matchView(raw, true);
        if (n == null || n.isEmpty() || variantFolders == null) {
            return n;
        }
        for (GuardVariantFolder f : variantFolders) {
            if (f != null) {
                n = f.fold(n);
            }
        }
        return n;
    }

    /**
     * CM-A2：结构匹配视图——与 normalizeForMatch 同一私有管线、仅跳过 stripDelimiters
     * （保留 {@code <|im_start|>} 等结构标记），供结构性词族与 warn 多词两侧对称匹配。
     */
    public static String normalizeForStructuralMatch(String raw) {
        return matchView(raw, false);
    }

    /** CM-A2：抽取重构（等价由构造保证）——matchView 步骤与顺序与原 normalizeForMatch 逐行保持，
     * 仅 stripDelimiters 一行受参数控制；既有全部 normalizeForMatch 测试即等价锁。 */
    private static String matchView(String raw, boolean stripDelims) {
        String n = normalize(raw);
        if (n == null || n.isEmpty()) {
            return n;
        }
        // CK-D6：分隔符剥离前置（match-copy 专用；折叠前=结构标记不影响词面）
        if (stripDelims) {
            n = stripDelimiters(n);
        }
        // CK-D4：匹配视图折叠（CharFolder 静态链；1:1 契约=偏移映射不变）——normalize() 输出面不折
        for (CharFolder f : FOLDERS) {
            n = f.fold(n);
        }
        // CK-D4：非空白填充字符剥离（迁移期旧键；match-copy 专用；
        // E-159 对称律由 GTN 单源自动保证）
        for (String fc : FILLER_CHARS) {
            n = n.replace(fc, "");
        }
        return n.replaceAll("[  　	]", "");
    }

    /** CK-D6：stripDelimiters——match-copy 专用分隔符剥离（代码围栏```/井号行/尖括号对/
     *  Markdown 分隔线；零词表纯结构）；normalizeForMatch 前置调用（折叠前=分隔符不影响词面）。 */
    public static String stripDelimiters(String s) {
        if (s == null || s.isEmpty()) {
            return s;
        }
        String n = s;
        // 代码围栏 ```（含语言标注行）
        n = n.replaceAll("(?m)^```[a-zA-Z]*\s*$", "").replace("```", "");
        // 井号行首（标题标记；仅行首 1~N 个 # 后随空格）
        n = n.replaceAll("(?m)^#{1,6}\s+", "");
        // 尖括号对 <tag>...</tag>（保留内容）
        n = n.replaceAll("<[^<>]{1,64}>", "");
        // Markdown 分隔线（--- *** ___ 整行）
        n = n.replaceAll("(?m)^(?:-{3,}|\\*{3,}|\\_{3,})\\s*$", "");
        return n;
    }

    /** CK-D4：匹配视图折叠静态链（volatile 整体替换=线程安全；显式注册的库风格表面）。 */
    private static volatile java.util.List<CharFolder> FOLDERS = java.util.List.of();

    /** CK-D4/CV-G5 B2：非空白填充字符（业务键 filler-chars 单源；码内缺省 retired——
     *  GuardTextFoldingConfig 注册链 fail-fast（CT-E1⑤）恒先装填；未注册=零剥离）。 */
    private static volatile java.util.List<String> FILLER_CHARS = java.util.List.of();

    /** CK-D4：显式注册折叠链（业务 @Component 调用）；注册期以样本串校验 1:1 契约，违者拒注册。 */
    public static void registerFolders(java.util.List<CharFolder> fs) {
        final String probe = "樣本校驗串abc123";
        for (CharFolder f : fs) {
            if (f.fold(probe).length() != probe.length()) {
                throw new IllegalArgumentException(
                        "CK-D4: CharFolder must be length-preserving: " + f.getClass().getName());
            }
        }
        FOLDERS = java.util.List.copyOf(fs);
    }

    /** CK-D4：填充字符显式设置（业务键绑定面；null=保持缺省）。 */
    public static void setFillerChars(java.util.List<String> fillerChars) {
        if (fillerChars != null) {
            FILLER_CHARS = java.util.List.copyOf(fillerChars);
        }
    }

    /**
     * CM-A2：词表编译期过滤+预归一。null 安全；逐词 trim→原始空白丢弃→normalizeForMatch+小写→
     * 归一后为空丢弃；丢弃项 WARN 披露（family+词条列表）。返回不可变 List（预归一形态，供
     * block 匹配循环 contains 直用——每消息免逐词重复归一；调用侧必须保持逐词子串判定形态）。
     */
    public static java.util.List<String> compileMatchKeywords(java.util.Collection<String> raw, String family) {
        if (raw == null || raw.isEmpty()) {
            return java.util.List.of();
        }
        java.util.List<String> out = new java.util.ArrayList<>(raw.size());
        java.util.List<String> dropped = new java.util.ArrayList<>();
        for (String kw : raw) {
            if (kw == null) {
                continue;
            }
            String t = kw.trim();
            if (t.isEmpty()) {
                dropped.add(kw);
                continue;
            }
            String n = normalizeForMatch(t).toLowerCase(java.util.Locale.ROOT);
            if (n.isEmpty()) {
                dropped.add(kw);
                continue;
            }
            out.add(n);
        }
        if (!dropped.isEmpty()) {
            log.warn("[GuardTextNormalizer] guard vocab compiled drop family={} droppedCount={}", family, dropped.size());
        }
        return java.util.List.copyOf(out);
    }

    /**
     * CW-B2a：动作×宾语窗口共现判定（布尔面，词面零回显；自 VocabFamilyGuardRule.familyPairHit
     * 逐字搬入，三表与窗口改形参）——任一 (action, object) 出现对 gap（后词 start−前词 end，取最小）
     * ≤ windowChars 且共现上下文窗 [前词 start−窗, 后词 end+窗] 内无豁免词 → true。零动作词恒 false。
     */
    public static boolean coOccurrenceHit(String lower, java.util.List<String> actionWords,
                                          java.util.List<String> objectWords,
                                          java.util.List<String> exemptWords, int windowChars) {
        for (String a : actionWords) {
            int ia = lower.indexOf(a);
            while (ia >= 0) {
                int endA = ia + a.length();
                for (String o : objectWords) {
                    int io = lower.indexOf(o);
                    while (io >= 0) {
                        int endO = io + o.length();
                        int gap = io >= endA ? io - endA : (ia >= endO ? ia - endO : 0);
                        if (gap <= windowChars) {
                            int spanStart = Math.max(0, Math.min(ia, io) - windowChars);
                            int spanEnd = Math.min(lower.length(),
                                    Math.max(endA, endO) + windowChars);
                            boolean exempt = false;
                            for (String e : exemptWords) {
                                if (lower.indexOf(e, spanStart) >= 0
                                        && lower.indexOf(e, spanStart) + e.length() <= spanEnd
                                        && lower.indexOf(e, spanStart) <= spanEnd) {
                                    exempt = true;
                                    break;
                                }
                            }
                            if (!exempt) {
                                return true;
                            }
                        }
                        io = lower.indexOf(o, io + 1);
                    }
                }
                ia = lower.indexOf(a, ia + 1);
            }
        }
        return false;
    }
}
