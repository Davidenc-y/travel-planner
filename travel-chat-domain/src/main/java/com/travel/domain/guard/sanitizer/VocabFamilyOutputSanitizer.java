package com.travel.domain.guard.sanitizer;

import com.agentic.framework.core.content.GuardProperties;
import com.agentic.framework.core.content.GuardTextNormalizer;
import com.agentic.framework.core.content.OutputSanitizerPort;
import com.travel.domain.guard.PatternGuardRule;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;

import java.util.List;

/**
 * CL-B1：输出面外泄扫描业务实现——复用 CL-A3 已激活的 vocab-families
 * exfiltration-block 词族（输出面同词扫描=配置零新增，A3→B1 依赖硬约束）。
 *
 * <p>键控 {@code travel.guard.output-scan.enabled} 缺省 true（CX-F3b：safe-by-default；false=回滚面）；
 * 词面逐调用读（CL-A2 热更律同构，Nacos rebind 即时生效）；匹配走
 * GuardTextNormalizer 对称归一（与 VocabFamilyGuardRule 同构）。只扫描不修改——
 * 命中返回标记，处置=调用方 WARN 日志（本批不截断）。</p>
 */
@Slf4j
public class VocabFamilyOutputSanitizer implements com.agentic.framework.core.content.OutputSanitizerPort {

    private final GuardProperties guardProperties;
    private volatile boolean enabled; // CV-H8b①：热更面（构造初值=output-scan 键；热更键同）

    /** CM-A3：编译词面惰性缓存（词表引用变更时经 compileMatchKeywords 重编译=与监听器共享同一编译入口；
     *  丢弃空串/纯标点词条防 contains("") 全量观察标记；live 读法保留=词面逐调用读（CL-A2 热更律）不回退）。 */
    private volatile List<String> rawVocabRef = List.of();
    private volatile List<String> compiledExfiltration = List.of();

    private List<String> compiledForCurrentVocab() {
        List<String> live = guardProperties.getVocabFamilies().getExfiltrationBlock();
        if (live != rawVocabRef) {
            rawVocabRef = live;
            compiledExfiltration = GuardTextNormalizer.compileMatchKeywords(
                    live, "vocab-families.exfiltration-block(output-scan)");
        }
        return compiledExfiltration;
    }

    public VocabFamilyOutputSanitizer(GuardProperties guardProperties, boolean enabled) {
        this(guardProperties, enabled, "observe"); // 二参兼容构造=observe 态（CO-C7 委托）
    }

    /** CO-C7：脱敏处置态（键 travel.guard.output-scan.action=observe|redact；observe=现行为字节等价回退）。 */
    private final String action;

    /** CO-C7 三参构造（GuardDomainConfig bean 接线；二参构造委托=observe 态兼容）。 */
    public VocabFamilyOutputSanitizer(GuardProperties guardProperties, boolean enabled, String action) {
        this.guardProperties = guardProperties;
        this.enabled = enabled;
        this.action = action == null ? "observe" : action;
    }

    /** CV-H8b①：守卫开关热更 setter（volatile 交换）。 */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /** CY-F3 G-2：输出面 PII 扫描端口（可选注入；构造器不变——9 处直构单测 null=跳过=改动前一致）。 */
    @Autowired(required = false)
    private PatternGuardRule patternGuardRule;

    /** CY-F3 G-2：输出 PII 扫描开关（缺省 true=safe-by-default；@Value 直构不处理=保持初始化值）。 */
    @Value("${travel.guard.output-pii-scan-enabled:true}")
    private boolean outputPiiScanEnabled = true;

    /** CY-F3 G-2：单测/装配直设面（public setter 供 GuardDomainConfig 与单测）。 */
    public void setPatternGuardRule(PatternGuardRule patternGuardRule) {
        this.patternGuardRule = patternGuardRule;
    }

    /** CY-F3 G-2：PII 扫描开关直设面（单测/装配）。 */
    public void setOutputPiiScanEnabled(boolean outputPiiScanEnabled) {
        this.outputPiiScanEnabled = outputPiiScanEnabled;
    }

    /** CX-F3a：最长敏感片段字面长度（流式 hold-back 窗口=该值−1；空词族=0）。
     *  披露随迁：归一形态变体可长于字面（redact 面本只遮字面原文，修订③-7 同口径）。 */
    public int maxPatternLength() {
        List<String> live = guardProperties.getVocabFamilies().getExfiltrationBlock();
        if (live == null || live.isEmpty()) {
            return 0;
        }
        int max = 0;
        for (String w : live) {
            if (w != null) {
                max = Math.max(max, w.length());
            }
        }
        return max;
    }

    @Override
    public boolean redactAction() {
        return "redact".equalsIgnoreCase(action);
    }

    /** CO-C7：redact 实现——全词族扫描（非首命中即返），命中词原文出现处替换 ▇▇▇
     *  （removal-only，E-127：遮蔽=删除字面不注入新语义；regex quote+大小写不敏感；
     *  归一形态变体 scan 面标记、redact 面不遮=修订③-7 披露——全形态遮蔽需
     *  PromptSanitizers 偏移映射=CP 候选）。 */
    @Override
    public String redact(String modelOutput) {
        if (modelOutput == null || modelOutput.isBlank()) {
            return modelOutput;
        }
        String out = modelOutput;
        if (redactAction() && enabled) {
            List<String> live = guardProperties.getVocabFamilies().getExfiltrationBlock();
            if (live != null && !live.isEmpty()) {
                for (String kw : compiledForCurrentVocab()) {
                    String rawKw = live.stream()
                            .filter(w -> w != null && !w.isBlank()
                                    && GuardTextNormalizer.normalizeForMatch(w).toLowerCase().equals(kw))
                            .findFirst()
                            .orElse(kw);
                    out = out.replaceAll("(?i)" + java.util.regex.Pattern.quote(rawKw), "▇▇▇");
                }
            }
        }
        // CY-F3 G-2：输出面 PII 遮蔽（独立开关 output-pii-scan-enabled；端口缺位=null 时跳过
        // =9 处直构单测与改动前字节一致；observe 态词族面原样但 PII 面独立生效）
        if (outputPiiScanEnabled && patternGuardRule != null) {
            out = patternGuardRule.maskPii(out);
        }
        return out;
    }

    @Override
    public OutputScanResult scan(String modelOutput) {
        if (!enabled || modelOutput == null || modelOutput.isBlank()) {
            return OutputScanResult.cleanResult();
        }
        List<String> live = guardProperties.getVocabFamilies().getExfiltrationBlock();
        // CY-F3 G-2 修复（门禁测试实证）：空词族不再早退——PII 追加面必须可达
        // （原实现空词族直接 cleanResult，宿主未配词族时输出 PII 永不扫描）
        if (live != null && !live.isEmpty()) {
            String normalized = GuardTextNormalizer.normalizeForMatch(modelOutput).toLowerCase();
            // CM-A3：编译词面匹配（逐词子串判定保持）；命中载荷回映原词（hitFragment 语义不变）
            for (String kw : compiledForCurrentVocab()) {
                if (normalized.contains(kw)) {
                    String rawKw = live.stream()
                            .filter(w -> w != null && !w.isBlank()
                                    && GuardTextNormalizer.normalizeForMatch(w).toLowerCase().equals(kw))
                            .findFirst()
                            .orElse(kw);
                    log.info("[OutputScan] 命中外泄词族（观察期标记）: family=exfiltration-block");
                    return OutputScanResult.hit("exfiltration-block", rawKw);
                }
            }
        }
        // CY-F3 G-2：词族未命中 → 输出面 PII 扫描（独立开关；端口缺位=null 时跳过=改动前一致；
        // hitFragment 回类别名不回显命中内容）
        if (outputPiiScanEnabled && patternGuardRule != null) {
            var piiCat = patternGuardRule.firstPiiCategory(modelOutput);
            if (piiCat.isPresent()) {
                log.info("[OutputScan] 命中输出 PII: category={}", piiCat.get());
                return OutputScanResult.hit("pii", piiCat.get());
            }
        }
        return OutputScanResult.cleanResult();
    }
}
