package com.travel.domain.guard;

import com.agentic.framework.core.content.GuardProperties;
import com.agentic.framework.core.content.GuardResult;
import com.agentic.framework.core.content.GuardRule;
import com.agentic.framework.core.content.GuardTextNormalizer;

/**
 * CK-D5：编码混淆试探解码规则（base64 / hex / percent / uXXXX 四形态）——解码产物作匹配副本判定，
 * 原文不改（PromptInjectionRule:73-74 check-copy 同律）；仅 block 不 warn；命中词不回显（BV-2 判例）。
 * 键 travel.guard.obfuscation-decode.enabled 默认 false（E-164 三件套）。GuardService List 自动收集。
 */
@org.springframework.stereotype.Component
public class ObfuscationDecodeRule implements GuardRule {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ObfuscationDecodeRule.class);
    private static final int MAX_LEN = 8192;

    private final GuardProperties properties;
    private final boolean enabled;

    public ObfuscationDecodeRule(GuardProperties properties,
                                 @org.springframework.beans.factory.annotation.Value("${travel.guard.obfuscation-decode.enabled:false}") boolean enabled) {
        this.properties = properties;
        this.enabled = enabled;
    }

    @Override
    public String name() {
        return "obfuscation-decode";
    }

    @Override
    public GuardResult check(String userId, String input) {
        if (!enabled || input == null || input.isBlank() || input.length() > MAX_LEN) {
            return GuardResult.allow();
        }
        for (String decoded : decodeCandidates(input)) {
            String view = GuardTextNormalizer.normalizeForMatch(decoded).toLowerCase();
            for (String kw : properties.getPromptInjection().getBlockKeywords()) {
                if (view.contains(GuardTextNormalizer.normalizeForMatch(kw).toLowerCase())) {
                    log.warn("[ObfuscationGuard] 编码载荷命中注入词并拦截: userId={}", userId);
                    return GuardResult.deny("输入包含不安全指令");
                }
            }
        }
        return GuardResult.allow();
    }

    /** base64 连续段(≥16)、hex 对(≥32 字符)、%XX 序列、uXXXX 转义；非法形态跳过。 */
    static java.util.List<String> decodeCandidates(String raw) {
        java.util.List<String> out = new java.util.ArrayList<>(4);
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("[A-Za-z0-9+/=]{16,}").matcher(raw);
        while (m.find()) {
            try {
                out.add(new String(java.util.Base64.getDecoder().decode(m.group()), java.nio.charset.StandardCharsets.UTF_8));
            } catch (IllegalArgumentException ignore) { /* 非 base64 */ }
        }
        java.util.regex.Matcher h = java.util.regex.Pattern.compile("(?:[0-9a-fA-F]{2}){16,}").matcher(raw);
        while (h.find()) {
            try {
                out.add(new String(java.util.HexFormat.of().parseHex(h.group()), java.nio.charset.StandardCharsets.UTF_8));
            } catch (IllegalArgumentException ignore) { /* 非 hex */ }
        }
        if (raw.indexOf('%') >= 0) {
            try {
                out.add(java.net.URLDecoder.decode(raw, java.nio.charset.StandardCharsets.UTF_8));
            } catch (IllegalArgumentException ignore) { /* 非法 % 序列 */ }
        }
        if (raw.contains("\\u")) {
            java.util.regex.Matcher u = java.util.regex.Pattern.compile("\\\\u([0-9a-fA-F]{4})").matcher(raw);
            StringBuilder sb = new StringBuilder();
            while (u.find()) {
                u.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(
                        String.valueOf((char) Integer.parseInt(u.group(1), 16))));
            }
            u.appendTail(sb);
            out.add(sb.toString());
        }
        return out;
    }
}
