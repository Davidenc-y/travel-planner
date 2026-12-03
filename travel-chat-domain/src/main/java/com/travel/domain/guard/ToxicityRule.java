package com.travel.domain.guard;

import lombok.extern.slf4j.Slf4j;
import jakarta.annotation.PostConstruct;
import org.springframework.core.annotation.Order;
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
 * <p>装配形态=@Order(30)
@Component 组件扫描（PromptInjectionRule:28 同型实锚），由
 * GuardDomainConfig 的 List&lt;GuardRule&gt; 注入自动收集，零额外装配行。
 * deny 理由为固定常量 {@link #DENY_REASON}——出码面（ChatGuardStep 40305）以
 * 理由判别（GuardResult 中立 record 不携带码）。</p>
 */
@Slf4j
@org.springframework.core.annotation.Order(30)
@Component
public class ToxicityRule implements GuardRule, GuardVocabRefreshListener.StagedReload {

    /** 毒性 deny 固定理由（出码判别锚；与 ErrorCode.CONTENT_BLOCKED 文案同源语义） */
    public static final String DENY_REASON = "输入包含不安全内容";

    private final GuardProperties properties;

    private volatile List<String> blockKeywords = List.of();
    /** CM-A2：block 词编译产物（compileMatchKeywords——滤空串+预归一小写，供 contains 直用）。 */
    private volatile List<String> compiledBlockKeywords = List.of();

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

    /** CK-C1：词表热重载——volatile 词面交换（空词表抛出=监听器保留旧面）。CM-A3：两段式。 */
    @Override
    public void reload(GuardProperties props) {
        Runnable swap = stageReload(props);
        if (swap != null) {
            swap.run();
        }
    }

    /** CM-A3：两阶段热更第一阶段——校验+编译（零字段写入）；返回 null=无面可换，抛出=监听器全量保留旧面。 */
    @Override
    public java.lang.Runnable stageReload(GuardProperties props) {
        if (!props.isEnabled() || !props.getToxicity().isEnabled()) {
            log.warn("[ToxicityGuard] 防护已关闭（travel.guard.enabled/toxicity.enabled=false），跳过词表校验");
            return null;
        }
        // CT-E2①：族聚合消费（禁双读——blockKeywords 平表面退役；各族词面聚合=有效 block 集）
        java.util.Map<String, List<String>> families = props.getToxicity().getFamilies();
        if (families == null || families.isEmpty()
                || families.values().stream().allMatch(v -> v == null || v.isEmpty())) {
            throw new IllegalStateException(
                    "travel.guard.toxicity.{family} 族词表未配置（CT-E2① fail-fast：九族聚合空集=拒绝静默放行）");
        }
        // 聚合（族名→词面平铺；计数面日志=族数+总词数，禁词条原文）
        List<String> aggregated = new java.util.ArrayList<>();
        for (java.util.Map.Entry<String, List<String>> e : families.entrySet()) {
            if (e.getValue() == null || e.getValue().isEmpty()) {
                continue;
            }
            // CV-G8 ③：最短词长门（装载期过滤；默认 1=零行为差）
            aggregated.addAll(props.filterTerms(e.getValue()));
        }
        final int famCount = (int) families.entrySet().stream()
                .filter(e -> e.getValue() != null && !e.getValue().isEmpty()).count();
        if (aggregated.isEmpty()) {
            throw new IllegalStateException("travel.guard.toxicity 族聚合空集（CT-E2① fail-fast）");
        }
        List<String> newBlock = List.copyOf(aggregated);
        // CM-A2：编译期过滤+预归一（每消息免逐词重复归一；block 匹配循环保持逐词子串判定）
        List<String> newCompiled = com.agentic.framework.core.content.GuardTextNormalizer
                .compileMatchKeywords(aggregated, "toxicity.block");
        return () -> {
            this.blockKeywords = newBlock;
            this.compiledBlockKeywords = newCompiled;
            log.info("[ToxicityGuard] 族词表已加载（CT-E2① 聚合）：families={} words={}", famCount, newBlock.size());
        };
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
        for (String kw : compiledBlockKeywords) {
            // CM-A2：kw 已编译预归一（与旧 per-message normalizeForMatch(kw).toLowerCase() 等值）；
            // 逐词子串判定形态保持——禁改集合成员判定
            if (normalized.contains(kw)) {
                // 命中词只进服务端日志不回显（防词表探测面，PromptInjectionRule 同规）
                log.warn("[ToxicityGuard] 命中毒性关键词并拦截: userId={}", userId);
                return GuardResult.deny(com.agentic.framework.core.content.GuardCategory.TOXICITY, DENY_REASON);
            }
        }
        return GuardResult.allow();
    }

    /** CM-A2：断言钩（包级可见）——block 命中=编译词条；空=零命中。 */
    java.util.List<String> matchedKeywords(String input) {
        if (input == null || input.isBlank()) {
            return List.of();
        }
        java.util.List<String> hits = new java.util.ArrayList<>();
        String normalized = com.agentic.framework.core.content.GuardTextNormalizer
                .normalizeForMatch(input).toLowerCase();
        for (String kw : compiledBlockKeywords) {
            if (normalized.contains(kw)) {
                hits.add(kw);
            }
        }
        return hits;
    }
}
