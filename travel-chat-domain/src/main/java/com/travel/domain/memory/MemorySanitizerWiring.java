package com.travel.domain.memory;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import com.agentic.framework.core.content.GuardProperties;
import com.agentic.framework.core.content.PatternProvider;
import com.agentic.framework.core.content.PromptSanitizers;
import com.travel.memory.shortterm.SummaryAssembler;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * CA-audit8：摘要压缩安全水位装配——把防护门卫同一词表（注入 block/warn + 角色 token +
 * 毒性 block）注入 {@link SummaryAssembler} 的可选消毒 patterns。
 *
 * <p><b>安全水位一致性原则</b>：持久化产物（会话摘要 Redis TTL 7 天，每轮注入组装）的安全
 * 水位不得低于实时组装产物（compose-exit sanitize）——修复前压缩链零消毒（fullText 原文
 * 直达压缩 LLM），warn 级放行内容可胁迫摘要生成指令型内容并持久注入后续每一轮。</p>
 *
 * <p>E-126 合规：词表值全业务 yml 持有（travel.guard.* 经 NamespaceBridge 投影），框架
 * PromptSanitizers 为纯函数单源；本装配器为业务侧纯接线零词值。</p>
 */
@Component
public class MemorySanitizerWiring {

    @Autowired(required = false)
    void wireSummarySanitizer(SummaryAssembler summaryAssembler,
                              PatternProvider patternProvider,
                              GuardProperties guardProperties) {
        List<Pattern> patterns = new ArrayList<>(patternProvider.injectionPatterns());
        patterns.addAll(PromptSanitizers.buildPatterns(PatternProvider.ROLE_TOKENS));
        GuardProperties.Toxicity toxicity = guardProperties.getToxicity();
        if (toxicity != null && toxicity.getBlockKeywords() != null && !toxicity.getBlockKeywords().isEmpty()) {
            patterns.addAll(PromptSanitizers.buildPatterns(toxicity.getBlockKeywords()));
        }
        summaryAssembler.setSanitizePatterns(patterns);
    }
}
