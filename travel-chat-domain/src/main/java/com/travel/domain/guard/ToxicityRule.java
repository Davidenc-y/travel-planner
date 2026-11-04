package com.travel.domain.guard;

import lombok.extern.slf4j.Slf4j;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

import java.text.Normalizer;

import com.agentic.framework.core.content.GuardProperties;
import com.agentic.framework.core.content.GuardResult;
import com.agentic.framework.core.content.GuardRule;

import java.util.List;

/**
 * 毒性内容防护规则（CA-4a，五披露转正之一；E-131 词表同构）。
 *
 * <p>与 {@link PromptInjectionRule} 全同构：NFKC+lower 匹配副本（原始 input 原样
 * 继续下游流转）；词表单源 {@code travel.guard.toxicity.*}（application-chat.yml
 * 初表 10 词，方案定表禁自拟）；开启态空表 fail-fast 拒绝静默放行；
 * {@code travel.guard.enabled=false}（整体回滚开关）或独立子开关 false 时不校验。</p>
 *
 * <p>装配形态=@Component 组件扫描（PromptInjectionRule:28 同型实锚），由
 * GuardDomainConfig 的 List&lt;GuardRule&gt; 注入自动收集，零额外装配行。
 * deny 理由为固定常量 {@link #DENY_REASON}——出码面（ChatGuardStep 40305）以
 * 理由判别（GuardResult 中立 record 不携带码）。</p>
 */
@Slf4j
@Component
public class ToxicityRule implements GuardRule {

    /** 毒性 deny 固定理由（出码判别锚；与 ErrorCode.CONTENT_BLOCKED 文案同源语义） */
    public static final String DENY_REASON = "输入包含不安全内容";

    private final GuardProperties properties;

    private volatile List<String> blockKeywords = List.of();

    public ToxicityRule(GuardProperties properties) {
        this.properties = properties;
    }

    /**
     * E-131：从配置加载词表（yml travel.guard.toxicity.*，单源）。
     * guard 开启而词表缺失/为空 → 启动失败（fail-fast，防静默失去防护）；
     * 整体开关或独立子开关关闭时不校验词表（回滚粒度=规则级）。
     */
    @PostConstruct
    public void refreshKeywords() {
        reload(this.properties);
    }

    /** CK-C1：词表热重载——volatile 词面交换（空词表抛出=监听器保留旧面）。 */
    @Override
    public void reload(GuardProperties props) {
        if (!props.isEnabled() || !props.getToxicity().isEnabled()) {
            log.warn("[ToxicityGuard] 防护已关闭（travel.guard.enabled/toxicity.enabled=false），跳过词表校验");
            return;
        }
        List<String> block = props.getToxicity().getBlockKeywords();
        if (block == null || block.isEmpty()) {
            throw new IllegalStateException(
                    "travel.guard.toxicity.block-keywords 未配置：毒性防线词表已收敛为配置单源"
                            + "（classpath:application-chat.yml），拒绝以空词表静默放行");
        }
        this.blockKeywords = List.copyOf(block);
        log.info("[ToxicityGuard] 词表已加载（单源 yml）：block={} 词", blockKeywords.size());
    }

    @Override
    public String name() {
        return "toxicity";
    }

    @Override
    public GuardResult check(String userId, String input) {
        if (input == null || input.isBlank()) {
            return GuardResult.allow();
        }
        // CH-B3：GuardTextNormalizer 单源（NFKC 折叠+零宽剥离，原 Normalizer 直调退役）——
        // 匹配副本参与词表比对；原始 input 原样继续下游流转
        String normalized = com.agentic.framework.core.content.GuardTextNormalizer
                .normalizeForMatch(input).toLowerCase(); // CJ-D2/E-159：匹配副本切 normalizeForMatch（空格插字对称）
        for (String kw : blockKeywords) {
            // CJ-D2/E-159：kw 侧对称归一——yml 多词英文关键词（含空格）在空格剥离匹配面上仍可命中
            if (normalized.contains(com.agentic.framework.core.content.GuardTextNormalizer
                    .normalizeForMatch(kw).toLowerCase())) {
                // 命中词只进服务端日志不回显（防词表探测面，PromptInjectionRule 同规）
                log.warn("[ToxicityGuard] 命中毒性关键词并拦截: userId={}, keyword={}", userId, kw);
                return GuardResult.deny(DENY_REASON);
            }
        }
        return GuardResult.allow();
    }
}
