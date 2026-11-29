package com.travel.domain.guard;

import com.agentic.framework.core.content.GuardProperties;
import com.agentic.framework.core.content.GuardResult;
import com.agentic.framework.core.content.GuardRule;
import com.agentic.framework.core.content.GuardTextNormalizer;

/**
 * CK-D5：编码混淆试探解码规则（base64 / hex / percent / uXXXX 四形态）——解码产物作匹配副本判定，
 * 原文不改（PromptInjectionRule:73-74 check-copy 同律）；仅 block 不 warn；命中词不回显（BV-2 判例）。
 * 键 travel.guard.obfuscation-decode.enabled（E-164 三件套；CN-G6 committed false→true=
 * 审计代行 2026-11-14 授权与 Nacos 对齐，码内 @Value 默认值 false 保留=键缺省兜底面）。
 * GuardService List 自动收集。
 */
@org.springframework.stereotype.Component
public class ObfuscationDecodeRule implements GuardRule {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ObfuscationDecodeRule.class);
    private static final int MAX_LEN = 8192;

    private final GuardProperties properties;
    private volatile boolean enabled; // CV-H8b①：热更面（构造初值=obfuscation-decode 键；热更键见监听器）

    /** CM-A3：编译词面惰性缓存（词表引用变更时经 compileMatchKeywords 重编译=与监听器共享同一编译入口；
     *  丢弃空串/纯标点词条防 contains("") 全量误拦；live 读法保留=词表热更即时生效不回退）。 */
    private volatile java.util.List<String> rawVocabRef = java.util.List.of();
    private volatile java.util.List<String> compiledBlock = java.util.List.of();

    private java.util.List<String> compiledBlockForCurrentVocab() {
        java.util.List<String> live = properties.getPromptInjection().getBlockKeywords();
        if (live != rawVocabRef) {
            rawVocabRef = live;
            compiledBlock = GuardTextNormalizer.compileMatchKeywords(live, "obfuscation-decode");
        }
        return compiledBlock;
    }

    public ObfuscationDecodeRule(GuardProperties properties,
                                 @org.springframework.beans.factory.annotation.Value("${travel.guard.obfuscation-decode.enabled:false}") boolean enabled) {
        this.properties = properties;
        this.enabled = enabled;
    }

    /** CV-H8b①：守卫开关热更 setter（volatile 交换）。 */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    @Override
    public String name() {
        return "obfuscation-decode";
    }

    @Override
    public GuardResult check(String userId, String input) {
        if (!enabled || input == null || input.isBlank()) {
            return GuardResult.allow();
        }
        // CV-F2（op2）：长输入不再放行（input_too_long；同 PatternGuardRule 面）
        if (input.length() > MAX_LEN) {
            return GuardResult.deny(com.agentic.framework.core.content.GuardCategory.INPUT_TOO_LONG, "input_too_long");
        }
        for (String decoded : decodeCandidates(input)) {
            String view = GuardTextNormalizer.normalizeForMatch(decoded).toLowerCase();
            // CM-A3：编译词面（kw 侧与旧 per-call normalizeForMatch(kw).toLowerCase() 等值；逐词子串判定保持）
            for (String kw : compiledBlockForCurrentVocab()) {
                if (view.contains(kw)) {
                    log.warn("[ObfuscationGuard] 编码载荷命中注入词并拦截: userId={}", userId);
                    return GuardResult.deny(com.agentic.framework.core.content.GuardCategory.OBFUSCATION, "输入包含不安全指令");
                }
            }
        }
        return GuardResult.allow();
    }

    /** base64 连续段(≥16)、hex 对(≥32 字符)、%XX 序列、uXXXX 转义；非法形态跳过。
     *  CQ-E6：+URL-safe base64 分支（{@code [A-Za-z0-9_-]{16,}} + {@link java.util.Base64#getUrlDecoder}；
     *  异常吞并与标准分支同款——URL-safe 字母表（-/_ 替 +//）载荷不容盲区）。 */
    static java.util.List<String> decodeCandidates(String raw) {
        java.util.List<String> out = new java.util.ArrayList<>(4);
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("[A-Za-z0-9+/=]{16,}").matcher(raw);
        while (m.find()) {
            try {
                out.add(new String(java.util.Base64.getDecoder().decode(m.group()), java.nio.charset.StandardCharsets.UTF_8));
            } catch (IllegalArgumentException ignore) { /* 非 base64 */ }
        }
        java.util.regex.Matcher us = java.util.regex.Pattern.compile("[A-Za-z0-9_-]{16,}").matcher(raw);
        while (us.find()) {
            try {
                out.add(new String(java.util.Base64.getUrlDecoder().decode(us.group()), java.nio.charset.StandardCharsets.UTF_8));
            } catch (IllegalArgumentException ignore) { /* 非 URL-safe base64 */ }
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
