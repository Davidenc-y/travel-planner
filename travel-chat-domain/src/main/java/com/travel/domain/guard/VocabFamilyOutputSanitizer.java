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

    public VocabFamilyOutputSanitizer(GuardProperties guardProperties, boolean enabled) {
        this.guardProperties = guardProperties;
        this.enabled = enabled;
    }

    @Override
    public OutputScanResult scan(String modelOutput) {
        if (!enabled || modelOutput == null || modelOutput.isBlank()) {
            return OutputScanResult.cleanResult();
        }
        List<String> words = guardProperties.getVocabFamilies().getExfiltrationBlock();
        if (words == null || words.isEmpty()) {
            return OutputScanResult.cleanResult();
        }
        String normalized = GuardTextNormalizer.normalizeForMatch(modelOutput).toLowerCase();
        for (String kw : words) {
            if (normalized.contains(GuardTextNormalizer.normalizeForMatch(kw).toLowerCase())) {
                log.info("[OutputScan] 命中外泄词族（观察期标记）: family=exfiltration-block");
                return OutputScanResult.hit("exfiltration-block", kw);
            }
        }
        return OutputScanResult.cleanResult();
    }
}
