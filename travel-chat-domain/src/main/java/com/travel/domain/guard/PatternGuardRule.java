package com.travel.domain.guard;

import com.agentic.framework.core.content.GuardProperties;
import com.agentic.framework.core.content.GuardResult;
import com.agentic.framework.core.content.GuardRule;
import com.agentic.framework.core.content.GuardTextNormalizer;
import lombok.extern.slf4j.Slf4j;
import jakarta.annotation.PostConstruct;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * CT-E2②：正则内容模式防护规则（pattern-rules 族；ObfuscationDecodeRule 同构接入）。
 *
 * <p>载体：{@code travel.guard.pattern-rules}（chat yml 消费主载体 + knowledge yml 桥投影双载体，
 * 双进程 guard 链均可装载）；条目=GuardProperties.PatternRuleSpec{pattern,category,action(BLOCK/WARN),
 * description}——模式字符串以正则形入 yml（预置 PII 结构面：证件 18 位含校验位/手机 11 位/
 * 银行卡 12-19 位；报告与日志只记类别计数，禁命中内容回显=BV-2 判例）。</p>
 *
 * <p>语义：归一化副本上 Pattern.matcher（normalizeForMatch 单源；原始 input 原样流转）；
 * 任一命中→按 action 分流：BLOCK=deny（固定理由按类别，禁内容回显）；WARN=计数日志后放行
 * （观测窗形态，GuardResult 无 warn 态=allow 承载）。装载失败(PatternSyntaxException)→
 * 两阶段热更零更新（StagedReload 同律）+boot fail-fast（词表面同律）。
 * 空列表=零新拦截（回滚面=清空列表或删键）。GuardService List 自动收集。</p>
 */
@Slf4j
@Order(50)
@Component
public class PatternGuardRule implements GuardRule, GuardVocabRefreshListener.StagedReload {

    private static final int MAX_LEN = 8192;

    private final GuardProperties properties;

    /** 编译产物（Pattern 预编译+category+action；volatile 交换=两阶段第二段） */
    private record CompiledPatternRule(Pattern pattern, String category, String action) {
    }

    private volatile List<CompiledPatternRule> compiled = List.of();

    public PatternGuardRule(GuardProperties properties) {
        this.properties = properties;
    }

    @PostConstruct
    public void refreshPatterns() {
        // CV-G5 B4：PII 类别名集合缺配置=启动失败（码内类别映射 retired）
        if (properties.getPiiCategories() == null || properties.getPiiCategories().isEmpty()) {
            throw new IllegalStateException(
                    "travel.guard.pii-categories 未配置或为空（CV-G5 B4：码内类别映射 retired）");
        }
        reload(this.properties);
    }

    /** 类别固定 deny 理由表（禁内容回显；未知类别=通用面）。 */
    /** CV-F3（op1）/CV-G5 B4：Pattern 条目 category → GuardCategory——PII 类别名集合
     *  改 yml travel.guard.pii-categories 单源（码内三字面 retired；其余=TOXICITY 兜底）。 */
    private com.agentic.framework.core.content.GuardCategory categoryOf(String category) {
        return properties.getPiiCategories() != null && properties.getPiiCategories().contains(category)
                ? com.agentic.framework.core.content.GuardCategory.PII
                : com.agentic.framework.core.content.GuardCategory.TOXICITY;
    }

    private static String denyReasonFor(String category) {
        return switch (category == null ? "" : category) {
            case "id-card" -> "输入包含证件号等敏感个人信息，请移除后重试";
            case "phone" -> "输入包含手机号等敏感个人信息，请移除后重试";
            case "bank-card" -> "输入包含银行卡号等敏感个人信息，请移除后重试";
            default -> "输入包含不安全内容";
        };
    }

    @Override
    public String name() {
        return "pattern-rules";
    }

    @Override
    public GuardResult check(String userId, String input) {
        if (input == null || input.isBlank()) {
            return GuardResult.allow();
        }
        // CV-F2（op2）：长输入不再放行——>MAX_SCAN_CHARS 拒绝（input_too_long；
        // 构造性占位样本面=超长输入内嵌标记不进扫描）
        if (input.length() > MAX_LEN) {
            return GuardResult.deny(com.agentic.framework.core.content.GuardCategory.INPUT_TOO_LONG, "input_too_long");
        }
        List<CompiledPatternRule> snapshot = compiled;
        if (snapshot.isEmpty()) {
            return GuardResult.allow(); // 空列表=零新拦截（回滚面）
        }
        // 归一化副本参与模式匹配（原始 input 原样继续下游流转）
        String normalized = GuardTextNormalizer.normalizeForMatch(input);
        String hitCategories = null;
        com.agentic.framework.core.content.GuardCategory firstWarnCategory = null;
        for (CompiledPatternRule rule : snapshot) {
            Matcher m = rule.pattern().matcher(normalized);
            if (!m.find()) {
                continue;
            }
            if ("BLOCK".equalsIgnoreCase(rule.action())) {
                log.warn("[PatternGuard] 正则模式命中并拦截: userId={}, category={}", userId, rule.category());
                return GuardResult.deny(categoryOf(rule.category()), denyReasonFor(rule.category()));
            }
            // WARN=计数日志后放行（观测窗形态；日志只记类别计数禁内容回显）
            hitCategories = (hitCategories == null ? rule.category() : hitCategories + "," + rule.category());
            if (firstWarnCategory == null) {
                firstWarnCategory = categoryOf(rule.category());
            }
        }
        if (hitCategories != null) {
            log.warn("[PatternGuard] 正则模式 WARN 观测命中: userId={}, categories={}", userId, hitCategories);
            // CW-E5a：WARN 态带类别放行（ChatGuardStep 计数面承载）
            return com.agentic.framework.core.content.GuardResult.warn(
                    firstWarnCategory, hitCategories);
        }
        return GuardResult.allow();
    }

    /** CM-A3 两阶段：校验+编译（零交换暂存）；PatternSyntaxException=词表面同律 fail-fast。 */
    @Override
    public void reload(GuardProperties props) {
        Runnable swap = stageReload(props);
        if (swap != null) {
            swap.run();
        }
    }

    @Override
    public Runnable stageReload(GuardProperties props) {
        List<GuardProperties.PatternRuleSpec> specs =
                props == null ? List.of() : props.getPatternRules();
        if (specs == null || specs.isEmpty()) {
            if (compiled.isEmpty()) {
                return null; // 无面可换（空=零新拦截）
            }
            return () -> this.compiled = List.of(); // 既有面清空（键面删除=回退）
        }
        List<CompiledPatternRule> staged = new ArrayList<>();
        for (GuardProperties.PatternRuleSpec spec : specs) {
            if (spec == null || spec.getPattern() == null || spec.getPattern().isBlank()) {
                throw new IllegalStateException(
                        "agentic.guard.pattern-rules 存在空 pattern 条目（CT-E2② fail-fast：禁静默跳过）");
            }
            String action = spec.getAction() == null ? "BLOCK" : spec.getAction().trim().toUpperCase();
            if (!"BLOCK".equals(action) && !"WARN".equals(action)) {
                throw new IllegalStateException(
                        "agentic.guard.pattern-rules 非法 action=" + action + "（CT-E2② fail-fast：仅 BLOCK/WARN）");
            }
            try {
                staged.add(new CompiledPatternRule(
                        Pattern.compile(spec.getPattern()), spec.getCategory(), action));
            } catch (PatternSyntaxException e) {
                throw new IllegalStateException(
                        "agentic.guard.pattern-rules 正则编译失败 category=" + spec.getCategory()
                                + "（CT-E2② fail-fast：词表面同律，禁静默跳过坏规则）", e);
            }
        }
        List<CompiledPatternRule> frozen = List.copyOf(staged);
        return () -> {
            this.compiled = frozen;
            log.info("[PatternGuard] 正则规则装载完成: rules={}（categories 计数面）", frozen.size());
        };
    }
}
