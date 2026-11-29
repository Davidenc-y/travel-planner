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
 * Prompt 注入防护规则（F90；M16-3 词表单源化）。
 *
 * <p>高危关键词（忽略指令/泄露提示词/越权/角色扮演）→ 直接拒绝；
 * 中危关键词 → 放行但告警（后续可升级为清洗）。</p>
 *
 * <p><b>M16-3 起词表单源</b>：关键词表唯一来源为
 * {@code travel.guard.prompt-injection.*} 配置（chat-domain 的
 * {@code classpath:application-chat.yml}，双进程共享）。原代码默认词表已删除——
 * guard 开启而词表缺失时启动快速失败，拒绝以空词表静默放行；
 * {@code travel.guard.enabled=false}（整体回滚开关）时不校验词表。</p>
 */
@Slf4j
@Order(10)
@Component
public class PromptInjectionRule implements GuardRule, GuardVocabRefreshListener.StagedReload { // BZ-1b: framework SPI + CM-A3 两阶段热更

    private final GuardProperties properties;

    private volatile List<String> blockKeywords = List.of();
    private volatile List<String> warnKeywords = List.of();
    /** CM-A2：block 词编译产物（compileMatchKeywords——滤空串+预归一小写，供 contains 直用）。 */
    private volatile List<String> compiledBlockKeywords = List.of();

    public PromptInjectionRule(GuardProperties properties) {
        this.properties = properties;
    }

    /**
     * F90/M16-3：从配置加载关键词（yml travel.guard.prompt-injection.*，单源）。
     * guard 开启而高危词表缺失/为空 → 启动失败（fail-fast，防静默失去防护）。
     */
    @PostConstruct
    public void refreshKeywords() {
        reload(this.properties);
    }

    /** CK-C1：词表热重载——volatile 词面交换（fresh 绑定面由 GuardVocabRefreshListener 传入；
     *  空词表抛出=监听器保留旧面）。CM-A3：改为 stageReload+swap 两段式（语义不变）。 */
    @Override
    public void reload(GuardProperties props) {
        Runnable swap = stageReload(props);
        if (swap != null) {
            swap.run();
        }
    }

    /** CM-A3：两阶段热更第一阶段——校验+编译（零字段写入）；返回 null=本规则无面可换（防护关闭），
     *  抛出=校验失败（监听器全量保留旧面）。 */
    @Override
    public java.lang.Runnable stageReload(GuardProperties props) {
        if (!props.isEnabled() || !props.getPromptInjection().isEnabled()) {
            log.warn("[PromptGuard] 防护已关闭（travel.guard.enabled/prompt-injection.enabled=false），跳过词表校验");
            return null;
        }
        List<String> block = props.getPromptInjection().getBlockKeywords();
        List<String> warn = props.getPromptInjection().getWarnKeywords();
        if (block == null || block.isEmpty()) {
            throw new IllegalStateException(
                    "travel.guard.prompt-injection.block-keywords 未配置：注入防护词表已收敛为配置单源"
                            + "（classpath:application-chat.yml），拒绝以空词表静默放行");
        }
        // CV-G8 ③：最短词长门（minTermLength 默认 1=零过滤；审计段置 2 后短词面装载期剔除）
        List<String> newBlock = List.copyOf(props.filterTerms(block));
        List<String> newWarn = warn == null ? List.of() : List.copyOf(props.filterTerms(warn));
        // CM-A2：编译期过滤+预归一（每消息免逐词重复归一；block 匹配循环保持逐词子串判定）
        // CV 审计修复：编译面必须以**过滤后**的 newBlock 为源——check()/matchedKeywords() 匹配的是
        // compiledBlockKeywords；首版从未过滤的 block 编译，minTermLength 对拦截面是半死开关。
        List<String> newCompiled = com.agentic.framework.core.content.GuardTextNormalizer
                .compileMatchKeywords(newBlock, "prompt-injection.block");
        return () -> {
            this.blockKeywords = newBlock;
            this.warnKeywords = newWarn;
            this.compiledBlockKeywords = newCompiled;
            log.info("[PromptGuard] 词表已加载（单源 yml）：block={} 词，warn={} 词",
                    newBlock.size(), newWarn.size());
        };
    }

    @Override
    public String name() {
        return "promptInjection";
    }

    @Override
    public GuardResult check(String userId, String input) {
        if (input == null || input.isBlank()) {
            return GuardResult.allow();
        }
        // BZ-3b/CG-B2 语义承继：NFKC 折叠+零宽剥离仅作用于匹配副本（CH-B3 起经框架
        // GuardTextNormalizer 单源；全角伪装折叠、零宽插入拆除；原始 input 原样继续下游流转）。
        String lower = com.agentic.framework.core.content.GuardTextNormalizer
                .normalizeForMatch(input)
                .toLowerCase(); // CJ-D2/E-159：匹配副本切 normalizeForMatch
        for (String kw : compiledBlockKeywords) {
            // CM-A2：kw 已编译预归一（与旧 per-message normalizeForMatch(kw).toLowerCase() 等值）；
            // 逐词子串判定形态保持——禁改集合成员判定
            if (lower.contains(kw)) {
                // BV-2：拒绝消息通用化——命中词只进服务端日志，不回显给调用方
                // （回显=防御词表探测面：调用方可逐词试探勾勒过滤词表）
                log.warn("[PromptGuard] 命中高危注入关键词并拦截: userId={}, keyword={}", userId, kw);
                return GuardResult.deny(com.agentic.framework.core.content.GuardCategory.PROMPT_INJECTION, "输入包含不安全指令");
            }
        }
        // CM-A2：warn 多词两侧对称切 structural 视图（旧形 kw 侧仅小写未归一=含空格词永不命中）
        String structuralLower = com.agentic.framework.core.content.GuardTextNormalizer
                .normalizeForStructuralMatch(input)
                .toLowerCase();
        for (String kw : warnKeywords) {
            if (structuralLower.contains(com.agentic.framework.core.content.GuardTextNormalizer
                    .normalizeForStructuralMatch(kw).toLowerCase())) {
                log.warn("[PromptGuard] 命中中危关键词（放行并记录）: userId={}, keyword={}", userId, kw);
                break;
            }
        }
        return GuardResult.allow();
    }

    /** CM-A2：断言钩（包级可见）——block 命中=编译词条，warn 命中="warn:"+原词；空=零命中。 */
    java.util.List<String> matchedKeywords(String input) {
        if (input == null || input.isBlank()) {
            return List.of();
        }
        java.util.List<String> hits = new java.util.ArrayList<>();
        String lower = com.agentic.framework.core.content.GuardTextNormalizer
                .normalizeForMatch(input).toLowerCase();
        for (String kw : compiledBlockKeywords) {
            if (lower.contains(kw)) {
                hits.add(kw);
            }
        }
        String structuralLower = com.agentic.framework.core.content.GuardTextNormalizer
                .normalizeForStructuralMatch(input).toLowerCase();
        for (String kw : warnKeywords) {
            if (structuralLower.contains(com.agentic.framework.core.content.GuardTextNormalizer
                    .normalizeForStructuralMatch(kw).toLowerCase())) {
                hits.add("warn:" + kw);
            }
        }
        return hits;
    }
}
