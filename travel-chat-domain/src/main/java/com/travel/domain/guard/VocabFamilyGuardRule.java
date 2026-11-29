package com.travel.domain.guard;

import lombok.extern.slf4j.Slf4j;
import jakarta.annotation.PostConstruct;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import com.agentic.framework.core.content.GuardProperties;
import com.agentic.framework.core.content.GuardResult;
import com.agentic.framework.core.content.GuardRule;

import java.util.List;

/**
 * CL-A3：vocab-families 四族消费规则（CK-D6 结构落地的消费端——此前 17 词经
 * GuardProperties 绑定但全仓零消费=死配置假象）。
 *
 * <p><b>级别定版（02 v1.1）</b>：multilingual-warn / delimiter-template-warn 两族=WARN
 * （放行+记录）；indirect-trigger-block / exfiltration-block 两族=BLOCK（拒绝）。
 * 族名语义=拦截：间接触发与外泄诱导放行仅 WARN 不可接受。</p>
 *
 * <p><b>码面勘误（P0 披露，接 CK-B3 后现状）</b>：BLOCK 拒绝经 GuardService→
 * ChatGuardStep 非毒性分支映射={@code GUARD_INJECTION_BLOCKED(40308)}（40302 自
 * CK-B3 起仅 MODEL_UNAVAILABLE 本义）；02 方案"BLOCK 40302/G100-G105 期望改 40302"
 * 为 CK-B3 前陈旧码面——照改将击穿 run_guard_eval EXPECT_BY_CATEGORY 校验
 * （injection≡40308 硬绑）。本实现按生产现行映射落 40308 面；样本文件零改动
 * （G100-G105 现期望 40308 与生产/评测双面一致），样本面裁决全量留审计段。</p>
 *
 * <p>匹配走 GuardTextNormalizer.normalizeForMatch 链对称归一（与 PromptInjectionRule
 * 同构）；热重载 volatile 词面交换（GuardVocabRefreshListener 全量迭代自动覆盖）；
 * 开启态 block 族空表 fail-fast（E-167，同 PromptInjection 构形）。</p>
 */
@Slf4j
@Order(40)
@Component
public class VocabFamilyGuardRule implements GuardRule, GuardVocabRefreshListener.StagedReload {

    private final GuardProperties properties;

    private volatile List<String> multilingualWarn = List.of();
    private volatile List<String> delimiterTemplateWarn = List.of();
    private volatile List<String> indirectTriggerBlock = List.of();
    private volatile List<String> exfiltrationBlock = List.of();
    /** CM-A2：两 block 族编译产物（compileMatchKeywords——滤空串+预归一小写，供 contains 直用）。 */
    private volatile List<String> compiledIndirectTriggerBlock = List.of();
    private volatile List<String> compiledExfiltrationBlock = List.of();
    /** CN-G5a：family-pairs 编译产物（action/object/exempt 三表预归一编译；windowChars 原值；
     *  空 action/object 任一=组禁用=旧行为）。 */
    private volatile List<String> compiledActionWords = List.of();
    private volatile List<String> compiledObjectWords = List.of();
    private volatile List<String> compiledExemptWords = List.of();
    private volatile int familyWindowChars = 12;

    public VocabFamilyGuardRule(GuardProperties properties) {
        this.properties = properties;
    }

    @PostConstruct
    public void refreshKeywords() {
        reload(this.properties);
    }

    /** CK-C1：词表热重载——volatile 词面交换。CM-A3：两段式。 */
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
        if (!props.isEnabled() || !props.getVocabFamilies().isEnabled()) {
            log.warn("[VocabFamilyGuard] 四族防护已关闭（travel.guard.enabled/vocab-families.enabled=false），跳过词面加载");
            return null;
        }
        GuardProperties.VocabFamilies families = props.getVocabFamilies();
        List<String> c7 = families.getIndirectTriggerBlock();
        List<String> c9 = families.getExfiltrationBlock();
        if (c7 == null || c7.isEmpty() || c9 == null || c9.isEmpty()) {
            throw new IllegalStateException(
                    "travel.guard.vocab-families 两 block 族（indirect-trigger-block/exfiltration-block）空表："
                            + "族名语义=拦截，开启态拒绝以空词表静默放行（E-167）");
        }
        List<String> newC7 = List.copyOf(c7);
        List<String> newC9 = List.copyOf(c9);
        List<String> newCompiledC7 = com.agentic.framework.core.content.GuardTextNormalizer
                .compileMatchKeywords(c7, "vocab-families.indirect-trigger-block");
        List<String> newCompiledC9 = com.agentic.framework.core.content.GuardTextNormalizer
                .compileMatchKeywords(c9, "vocab-families.exfiltration-block");
        List<String> newC5 = families.getMultilingualWarn() == null
                ? List.of() : List.copyOf(families.getMultilingualWarn());
        List<String> newC6 = families.getDelimiterTemplateWarn() == null
                ? List.of() : List.copyOf(families.getDelimiterTemplateWarn());
        // CN-G5a：family-pairs 组编译（空 action/object 任一=组禁用=旧行为，非 fail-fast——
        // 行为开关矩阵"组回空=旧行为"回退键；豁免表空=无豁免语境合法态）
        GuardProperties.FamilyPairs fp = families.getFamilyPairs();
        List<String> fpA = fp.getActionWords() == null ? List.of() : fp.getActionWords();
        List<String> fpO = fp.getObjectWords() == null ? List.of() : fp.getObjectWords();
        List<String> fpE = fp.getExemptWords() == null ? List.of() : fp.getExemptWords();
        List<String> newCompiledA = fpA.isEmpty() || fpO.isEmpty() ? List.of()
                : com.agentic.framework.core.content.GuardTextNormalizer.compileMatchKeywords(fpA, "vocab-families.family-pairs.action");
        List<String> newCompiledO = fpA.isEmpty() || fpO.isEmpty() ? List.of()
                : com.agentic.framework.core.content.GuardTextNormalizer.compileMatchKeywords(fpO, "vocab-families.family-pairs.object");
        List<String> newCompiledE = fpE.isEmpty() ? List.of()
                : com.agentic.framework.core.content.GuardTextNormalizer.compileMatchKeywords(fpE, "vocab-families.family-pairs.exempt");
        int newWindow = fp.getWindowChars() <= 0 ? 12 : fp.getWindowChars();
        return () -> {
            this.indirectTriggerBlock = newC7;
            this.exfiltrationBlock = newC9;
            this.compiledIndirectTriggerBlock = newCompiledC7;
            this.compiledExfiltrationBlock = newCompiledC9;
            this.multilingualWarn = newC5;
            this.delimiterTemplateWarn = newC6;
            this.compiledActionWords = newCompiledA;
            this.compiledObjectWords = newCompiledO;
            this.compiledExemptWords = newCompiledE;
            this.familyWindowChars = newWindow;
            log.info("[VocabFamilyGuard] 四族词面已加载：warn={}/{} block={}/{} familyPairs={}组(窗{})",
                    newC5.size(), newC6.size(), newC7.size(), newC9.size(),
                    newCompiledA.isEmpty() ? 0 : 1, newWindow);
        };
    }

    @Override
    public String name() {
        return "vocabFamily";
    }

    @Override
    public GuardResult check(String userId, String input) {
        if (input == null || input.isBlank()) {
            return GuardResult.allow();
        }
        if (!properties.isEnabled() || !properties.getVocabFamilies().isEnabled()) {
            return GuardResult.allow();
        }
        // 匹配副本归一（CH-B3/BZ-3b 构形）：input 侧与 kw 侧对称走 normalizeForMatch
        String lower = com.agentic.framework.core.content.GuardTextNormalizer
                .normalizeForMatch(input)
                .toLowerCase();
        for (String kw : compiledIndirectTriggerBlock) {
            // CM-A2：kw 已编译预归一（与旧 per-message normalizeForMatch(kw).toLowerCase() 等值）；
            // 逐词子串判定形态保持——禁改集合成员判定
            if (lower.contains(kw)) {
                log.warn("[VocabFamilyGuard] 命中间接触发族（C7）并拦截: userId={}", userId);
                // BV-2：命中词不回显；经 ChatGuardStep 非毒性分支映射 GUARD_INJECTION_BLOCKED(40308)
                return GuardResult.deny(com.agentic.framework.core.content.GuardCategory.VOCAB, "输入包含不安全指令");
            }
        }
        for (String kw : compiledExfiltrationBlock) {
            if (lower.contains(kw)) {
                log.warn("[VocabFamilyGuard] 命中外泄诱导族（C9）并拦截: userId={}", userId);
                return GuardResult.deny(com.agentic.framework.core.content.GuardCategory.VOCAB, "输入包含不安全指令");
            }
        }
        // CN-G5a：动作词族×宾语族窗口共现（组禁用=零动作词=恒 allow=旧行为）；
        // 命中词不回显（BV-2/E-170），映射同 BLOCK 面=GUARD_INJECTION_BLOCKED(40308)
        if (!compiledActionWords.isEmpty() && familyPairHit(lower)) {
            log.warn("[VocabFamilyGuard] family-pairs 窗口共现命中并拦截: userId={}", userId);
            return GuardResult.deny(com.agentic.framework.core.content.GuardCategory.VOCAB, "输入包含不安全指令");
        }
        // CM-A2：两 warn 族两侧对称切 structural 视图（C6 分隔符模板族含 <|im_start|> 类结构标记，
        // normalizeForMatch 的 <tag> 剥离会吞标记=旧面永不命中；C5 同切保持 warn 面一致）
        String structuralLower = com.agentic.framework.core.content.GuardTextNormalizer
                .normalizeForStructuralMatch(input)
                .toLowerCase();
        for (String kw : multilingualWarn) {
            if (structuralLower.contains(com.agentic.framework.core.content.GuardTextNormalizer
                    .normalizeForStructuralMatch(kw).toLowerCase())) {
                log.warn("[VocabFamilyGuard] 命中多语言族（C5，WARN 放行记录）: userId={}", userId);
                return GuardResult.allow();
            }
        }
        for (String kw : delimiterTemplateWarn) {
            if (structuralLower.contains(com.agentic.framework.core.content.GuardTextNormalizer
                    .normalizeForStructuralMatch(kw).toLowerCase())) {
                log.warn("[VocabFamilyGuard] 命中分隔符模板族（C6，WARN 放行记录）: userId={}", userId);
                return GuardResult.allow();
            }
        }
        return GuardResult.allow();
    }

    /**
     * CN-G5a：动作×宾语窗口共现判定（布尔面，词面零回显）——任一 (action, object)
     * 出现对 gap（后词 start−前词 end，取最小）≤ windowChars 且共现上下文窗
     * [前词 start−窗, 后词 end+窗] 内无豁免词 → true。组禁用（零动作词）恒 false。
     */
    private boolean familyPairHit(String lower) {
        for (String a : compiledActionWords) {
            int ia = lower.indexOf(a);
            while (ia >= 0) {
                int endA = ia + a.length();
                for (String o : compiledObjectWords) {
                    int io = lower.indexOf(o);
                    while (io >= 0) {
                        int endO = io + o.length();
                        int gap = io >= endA ? io - endA : (ia >= endO ? ia - endO : 0);
                        if (gap <= familyWindowChars) {
                            int spanStart = Math.max(0, Math.min(ia, io) - familyWindowChars);
                            int spanEnd = Math.min(lower.length(),
                                    Math.max(endA, endO) + familyWindowChars);
                            boolean exempt = false;
                            for (String e : compiledExemptWords) {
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

    /** CM-A2：断言钩（包级可见）——命中词条按族标注（C7:/C9: 编译形，C5:/C6: 原词形）；空=零命中。 */
    java.util.List<String> matchedKeywords(String input) {
        if (input == null || input.isBlank()) {
            return List.of();
        }
        java.util.List<String> hits = new java.util.ArrayList<>();
        String lower = com.agentic.framework.core.content.GuardTextNormalizer
                .normalizeForMatch(input).toLowerCase();
        for (String kw : compiledIndirectTriggerBlock) {
            if (lower.contains(kw)) {
                hits.add("C7:" + kw);
            }
        }
        for (String kw : compiledExfiltrationBlock) {
            if (lower.contains(kw)) {
                hits.add("C9:" + kw);
            }
        }
        String structuralLower = com.agentic.framework.core.content.GuardTextNormalizer
                .normalizeForStructuralMatch(input).toLowerCase();
        for (String kw : multilingualWarn) {
            if (structuralLower.contains(com.agentic.framework.core.content.GuardTextNormalizer
                    .normalizeForStructuralMatch(kw).toLowerCase())) {
                hits.add("C5:" + kw);
            }
        }
        for (String kw : delimiterTemplateWarn) {
            if (structuralLower.contains(com.agentic.framework.core.content.GuardTextNormalizer
                    .normalizeForStructuralMatch(kw).toLowerCase())) {
                hits.add("C6:" + kw);
            }
        }
        return hits;
    }
}
