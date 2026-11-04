package com.agentic.framework.core.content;

import java.text.Normalizer;

/**
 * Guard 链文本归一器（CH-B3/v2.0.9.30）：NFKC 折叠 + 零宽字符剥离的纯函数单源。
 *
 * <p>CG-B2 在 PromptInjectionRule 单点引入 zero-width strip（U+200B~U+200D/U+FEFF
 * 零宽插入可拆断词表字面命中）；CH-B3 将其提升为框架级单源并接线五面
 * （ToxicityRule / PromptInjectionRule / WebEnrichExtractor.containsHighRisk /
 * ToolOutputSanitizer / AttractionImportServiceImpl metric 种子）——各面匹配副本
 * 统一经本归一器，原始输入原样继续下游流转（check-copy 语义不変）。</p>
 *
 * <p>归一序=NFKC 先、零宽剥离后（与 CG-B2 PromptInjectionRule 现行序逐字对齐；
 * 零宽字符不受 NFKC 影响，两序等价）。中立性：纯静态工具，零 Spring 注解零词表。</p>
 */
public final class GuardTextNormalizer {

    private GuardTextNormalizer() {
    }

    /** 同形字折叠表（CI-B6）：西里尔/扩展拉丁→视觉同形 ASCII（防 "jаilbreаk" 穿透 contains）。 */
    private static final String[][] HOMOGLYPHS = {
            {"а", "a"}, {"е", "e"}, {"о", "o"}, {"р", "p"}, {"с", "c"},
            {"у", "y"}, {"х", "x"}, {"і", "i"}, {"ј", "j"}, {"ѕ", "s"},
            {"ԁ", "d"}, {"ɡ", "g"}, {"ԛ", "q"}, {"ԝ", "w"},
    };

    /** 归一视图：NFKC 折叠（全角/兼容伪装→标准形）+ 零宽字符剥离（CI-B6 扩容）+ 同形字折叠；null 安全透传。 */
    public static String normalize(String raw) {
        if (raw == null || raw.isEmpty()) {
            return raw;
        }
        String n = Normalizer.normalize(raw, Normalizer.Form.NFKC)
                // CI-B6：零宽族扩容——软连字符/词连接符/不可见算子/变体选择符/LRM-RLM
                .replaceAll("[\\u200B-\\u200F\\u00AD\\u2060-\\u2064\\uFEFF\\uFE0F]", "");
        for (String[] pair : HOMOGLYPHS) {
            n = n.replace(pair[0], pair[1]);
        }
        return n;
    }

    /**
     * CJ-D2/E-159：仅匹配副本专用——normalize 全语义 + 空格族剥离（U+0020/U+00A0/U+3000/U+0009），
     * 供词表匹配双侧对称归一（规则匹配副本+PatternProvider 关键词编译+WebEnrichExtractor 匹配副本）。
     * 输出禁止入库/入 prompt——内容面走 normalize 本体（ToolOutputSanitizer 消费面保持不动）。
     */
    public static String normalizeForMatch(String raw) {
        String n = normalize(raw);
        if (n == null || n.isEmpty()) {
            return n;
        }
        // CK-D6：分隔符剥离前置（match-copy 专用；折叠前=结构标记不影响词面）
        n = stripDelimiters(n);
        // CK-D4：匹配视图折叠（CharFolder 静态链；1:1 契约=偏移映射不变）——normalize() 输出面不折
        for (CharFolder f : FOLDERS) {
            n = f.fold(n);
        }
        // CK-D4：非空白填充字符剥离（travel.guard.guard-text.filler-chars；match-copy 专用；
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

    /** CK-D4：非空白填充字符（业务键 filler-chars；缺省 ·*_-~.、。；置空=零剥离）。 */
    private static volatile java.util.List<String> FILLER_CHARS =
            java.util.List.of("·", "*", "_", "-", "~", ".", "、", "。");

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
}
