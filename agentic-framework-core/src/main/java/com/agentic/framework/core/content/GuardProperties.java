package com.agentic.framework.core.content;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 安全防护配置（BZ-1b 直迁，结构与缺省值和宿主原类逐字节等价）：
 * 对应 yml {@code agentic.guard.*}（键引用属业务侧装配，经 NamespaceBridge 投影旧键续命）。
 *
 * <p>中立性：纯 @Data 载体零 Spring 注解——绑定（Binder/@EnableConfigurationProperties）
 * 由业务侧 @Bean 执行。</p>
 */
@Data
public class GuardProperties {

    /** 总开关；false → 全部防护关闭（回滚开关） */
    private boolean enabled = true;

    private PromptInjection promptInjection = new PromptInjection();

    private Toxicity toxicity = new Toxicity();

    private CircuitBreaker circuitBreaker = new CircuitBreaker();

    @Data
    public static class PromptInjection {
        private boolean enabled = true;
        private List<String> blockKeywords = new ArrayList<>();
        private List<String> warnKeywords = new ArrayList<>();
    }

    /** CK-D6：词表四新族（C5 多语言 warn / C6 分隔符模板标记 warn / C7 间接触发语 block /
     *  C9 外泄诱导 block）——E-167：执行器零词条撰写（空族+结构接线；词条审计段录入后
     *  vocab-sync 断言非空才可开 enabled）。框架持结构零词值（同 Toxicity 先例）。 */
    private final VocabFamilies vocabFamilies = new VocabFamilies();

    public VocabFamilies getVocabFamilies() {
        return vocabFamilies;
    }

    @Data
    public static class VocabFamilies {
        private boolean enabled = false; // 总门：词条录入后审计段开启
        private List<String> multilingualWarn = new ArrayList<>();     // C5
        private List<String> delimiterTemplateWarn = new ArrayList<>(); // C6
        private List<String> indirectTriggerBlock = new ArrayList<>();  // C7
        private List<String> exfiltrationBlock = new ArrayList<>();     // C9
        /** CN-G5a：动作词族×宾语族 N 字窗共现组（E-170：框架持结构零词值，词面由 yml 投影注入；
         *  空 action/object 两表任一=组禁用=旧行为（行为开关矩阵回退键）；windowChars 默认 12）。 */
        private FamilyPairs familyPairs = new FamilyPairs();
    }

    /** CN-G5a：family-pairs 四子键（action-words/object-words/exempt-words/window-chars）。 */
    @Data
    public static class FamilyPairs {
        private List<String> actionWords = new ArrayList<>();
        private List<String> objectWords = new ArrayList<>();
        private List<String> exemptWords = new ArrayList<>();
        private int windowChars = 12;
    }

    /** CT-E2②：pattern-rules 正则规则结构（pattern/category/action/description；
     *  PatternGuardRule 编译消费；装载失败=业务侧 fail-fast。框架持结构零值）。 */
    private final List<PatternRuleSpec> patternRules = new ArrayList<>();

    public List<PatternRuleSpec> getPatternRules() {
        return patternRules;
    }

    /** CT-E2②：正则规则条目载体（action=BLOCK/WARN）。 */
    @Data
    public static class PatternRuleSpec {
        private String pattern;
        private String category;
        private String action = "BLOCK";
        private String description = "";
    }

    /** CA-4a/E-131：毒性防线嵌套段——框架持结构零词值（词表由 yml 投影注入）；
     * 独立子开关=规则级回退粒度；开启态空表由业务规则 fail-fast（与 PromptInjection 同构）。
     * CT-E2①：单平表拆族——families 键=分类族名→词面列表（聚合消费；禁双读=blockKeywords
     * 消费面退役，字段骨架保留零值=兼容形态）。 */
    @Data
    public static class Toxicity {
        private boolean enabled = true;
        private List<String> blockKeywords = new ArrayList<>();
        /** CT-E2①：族键 Map（political/violence/porn/contraband/fraud/self-harm/trafficking/cyber/privacy-intent） */
        private java.util.Map<String, List<String>> families = new java.util.LinkedHashMap<>();
    }

    @Data
    public static class CircuitBreaker {
        private int failureThreshold = 3;
        private long windowMs = 60_000;
        private long openTimeoutMs = 15_000;
    }
}
