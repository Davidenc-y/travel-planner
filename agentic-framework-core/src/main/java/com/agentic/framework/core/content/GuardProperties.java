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

    /** 绑定前缀（框架键面单源：宿主经本常量引用，不在业务码里直写 agentic.* 键——E-145）。 */
    public static final String PREFIX = "agentic.guard";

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
        /** CV-G4a/CV-H2②：角色伪装行首（chat 域 committed 载体单源绑定；逗号串→List 松散绑定）。 */
        private List<String> roleLinePrefixes = new ArrayList<>();
    }

    /** CK-D6：词表四新族（C5 多语言 warn / C6 分隔符模板标记 warn / C7 间接触发语 block /
     *  C9 外泄诱导 block）——E-167：执行器零词条撰写（空族+结构接线；词条审计段录入后
     *  vocab-sync 断言非空才可开 enabled）。框架持结构零词值（同 Toxicity 先例）。 */
    private final VocabFamilies vocabFamilies = new VocabFamilies();

    public VocabFamilies getVocabFamilies() {
        return vocabFamilies;
    }

    /** CW-E5a：词表变体折叠器名清单（缺省空=旧行为；装配 GuardVariantFolder 列表消费）。 */
    private java.util.List<String> variantFolders = new ArrayList<>();

    /** CW-E5a/CX-F4b：近形替换对（元素形态 k=v——Spring Binder 对 CJK 键的 Map<String,String>
     *  不可绑（CJK 字符并入前元素静默为空/BindException，CL-C9 别名表同坑判例），
     *  故以 k=v 列表承载、nearShapeMap() 派生；ConfiguredNearShapeFolder 消费；缺省空=不启用）。 */
    private java.util.List<String> nearShapePairs = new java.util.ArrayList<>();

    /** CX-F4b：拼音折叠映射（键=ASCII 拼音串——Map 形态合法；人工词条量具面；缺省空=不上链）。 */
    private java.util.Map<String, String> pinyinTable = new java.util.LinkedHashMap<>();

    /** k=v 列表 → 有序映射（首个 '=' 分隔；k/v 均不 trim 剥离=配置原文保真；空行/无 '=' 丢弃）。 */
    public java.util.Map<String, String> nearShapeMap() {
        if (nearShapePairs == null || nearShapePairs.isEmpty()) {
            return java.util.Map.of();
        }
        java.util.Map<String, String> out = new java.util.LinkedHashMap<>();
        for (String pair : nearShapePairs) {
            if (pair == null || pair.isBlank()) {
                continue;
            }
            int i = pair.indexOf('=');
            if (i <= 0) {
                continue;
            }
            out.put(pair.substring(0, i), pair.substring(i + 1));
        }
        return out;
    }

    public java.util.Map<String, String> getPinyinTable() {
        return pinyinTable;
    }

    public void setPinyinTable(java.util.Map<String, String> v) {
        this.pinyinTable = v == null ? java.util.Map.of() : v;
    }

    public java.util.List<String> getVariantFolders() {
        return variantFolders;
    }

    public void setVariantFolders(java.util.List<String> v) {
        this.variantFolders = v == null ? java.util.List.of() : v;
    }

    public java.util.List<String> getNearShapePairs() {
        return nearShapePairs;
    }

    public void setNearShapePairs(java.util.List<String> v) {
        this.nearShapePairs = v == null ? java.util.List.of() : v;
    }

    /** CW-B2a：意图模板总开关（agentic.guard.intent-templates-enabled，默认 false=旧行为）。 */
    private boolean intentTemplatesEnabled = false;    /** CW-B2a：多组具名意图模板（agentic.guard.intent-templates[i].*）；词条只经 Nacos 下发。 */
    private java.util.List<IntentTemplate> intentTemplates = java.util.List.of();

    public boolean isIntentTemplatesEnabled() { return intentTemplatesEnabled; }
    public void setIntentTemplatesEnabled(boolean v) { this.intentTemplatesEnabled = v; }
    public java.util.List<IntentTemplate> getIntentTemplates() { return intentTemplates; }
    public void setIntentTemplates(java.util.List<IntentTemplate> v) { this.intentTemplates = v == null ? java.util.List.of() : v; }

    /** CW-B2a：意图模板（all-of：动作词×宾语词在 windowChars 内共现，且共现窗内无豁免词）。 */
    @Data
    public static class IntentTemplate {
        private String name = "template";
        private boolean enabled = true;
        /** BLOCK | WARN */
        private String severity = "BLOCK";
        /** GuardCategory 枚举名（缺省 TOXICITY → 出码 40305） */
        private String category = "TOXICITY";
        private List<String> actionWords = new ArrayList<>();
        private List<String> objectWords = new ArrayList<>();
        private List<String> exemptWords = new ArrayList<>();
        private int windowChars = 12;
    }

    /**
     * CV-H8b①：守卫开关热更——只复制四个布尔（总开关/prompt-injection/toxicity/vocab-families）。
     * 词表/正则/预算不动：词面由两阶段 StagedReload 管辖，预算走监听器显式 Binder 分支。
     */
    public void applySwitchesFrom(GuardProperties fresh) {
        this.enabled = fresh.enabled;
        // CX-F4b：折叠面词表/映射随热更同步（原四布尔直拷=nearShape/pinyin/variantFolders
        // 改配置后 live 实例永不生效=折叠器恒旧面缺陷修复）
        this.variantFolders = fresh.variantFolders;
        this.nearShapePairs = fresh.nearShapePairs;
        this.pinyinTable = fresh.pinyinTable;
        if (this.promptInjection != null && fresh.promptInjection != null) {
            this.promptInjection.setEnabled(fresh.promptInjection.isEnabled());
        }
        if (this.toxicity != null && fresh.toxicity != null) {
            this.toxicity.setEnabled(fresh.toxicity.isEnabled());
        }
        this.vocabFamilies.setEnabled(fresh.vocabFamilies.isEnabled());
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

    /** CV-G5 B4：PII 类别名集合（yml travel.guard.pii-categories 单源；原 categoryOf switch 三字面 retired） */
    private final List<String> piiCategories = new ArrayList<>();

    public List<String> getPiiCategories() {
        return piiCategories;
    }

    /** CV-G8 ③：最短词长门（默认 1=旧行为字节等价；审计段据消毒收缩率统计决定置 2——
     *  装载面经 {@link #filterTerms(List)} 剔除短于门限的词面；Binder 标量绑定=getter/setter 对） */
    private int minTermLength = 1;

    public int getMinTermLength() {
        return minTermLength;
    }

    public void setMinTermLength(int minTermLength) {
        this.minTermLength = minTermLength;
    }

    /** 词面长度门过滤（装载面调用；minTermLength<=1=原样返回零行为差；null 透传）。 */
    public List<String> filterTerms(List<String> terms) {
        if (terms == null || minTermLength <= 1) {
            return terms;
        }
        List<String> out = new ArrayList<>();
        for (String t : terms) {
            if (t != null && t.length() >= minTermLength) {
                out.add(t);
            }
        }
        return out;
    }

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
     * CT-E2①：单平表拆族——families 键=分类族名→词面列表（聚合消费）。
     * CV-I2①：blockKeywords 骨架字段退役（消费面已随 CT-E2① 收敛族读,字段零读者经
     * 全仓 grep 确证后删除——yml 无该键,绑定面零影响）。 */
    @Data
    public static class Toxicity {
        private boolean enabled = true;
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
