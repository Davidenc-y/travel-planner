package com.travel.domain.guard;

import com.agentic.framework.core.content.GuardProperties;
import com.agentic.framework.core.content.GuardTextNormalizer;
import com.agentic.framework.core.content.OutputSanitizerPort;
import lombok.extern.slf4j.Slf4j;

import java.util.List;

/**
 * CL-B1：输出面外泄扫描业务实现——复用 CL-A3 已激活的 vocab-families
 * exfiltration-block 词族（输出面同词扫描=配置零新增，A3→B1 依赖硬约束）。
 *
 * <p>键控 {@code travel.guard.output-scan.enabled} 默认 false（观察期=零行为回滚面）；
 * 词面逐调用读（CL-A2 热更律同构，Nacos rebind 即时生效）；匹配走
 * GuardTextNormalizer 对称归一（与 VocabFamilyGuardRule 同构）。只扫描不修改——
 * 命中返回标记，处置=调用方 WARN 日志（本批不截断）。</p>
 */
@Slf4j
public class VocabFamilyOutputSanitizer implements OutputSanitizerPort {

    private final GuardProperties guardProperties;
    private final boolean enabled;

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
        this.guardProperties = guardProperties;
        this.enabled = enabled;
    }

    @Override
    public OutputScanResult scan(String modelOutput) {
        if (!enabled || modelOutput == null || modelOutput.isBlank()) {
            return OutputScanResult.cleanResult();
        }
        List<String> live = guardProperties.getVocabFamilies().getExfiltrationBlock();
        if (live == null || live.isEmpty()) {
            return OutputScanResult.cleanResult();
        }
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
        return OutputScanResult.cleanResult();
    }
}
