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
}
