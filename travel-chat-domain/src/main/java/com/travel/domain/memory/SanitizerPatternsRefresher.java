package com.travel.domain.memory;

import com.agentic.framework.core.content.ContentSanitizerPort;
import com.agentic.framework.core.content.GuardProperties;
import com.agentic.framework.core.content.PatternProvider;
import com.agentic.framework.core.content.PromptSanitizers;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * CY-D5 op5：记忆消毒面热更器——重算注入族+毒性族聚合模式并桥接活词面端口刷新
 * （GuardVocabRefreshListener 守卫分支末尾调用；端口非活词面形态=静默跳过）。
 */
@Slf4j
@Component
public class SanitizerPatternsRefresher {

    private final ContentSanitizerPort port;
    private final PatternProvider patternProvider;
    private final GuardProperties guardProperties;

    public SanitizerPatternsRefresher(ContentSanitizerPort port,
                                      PatternProvider patternProvider,
                                      GuardProperties guardProperties) {
        this.port = port;
        this.patternProvider = patternProvider;
        this.guardProperties = guardProperties;
    }

    /** 重算当前词面（注入族+毒性族聚合，与 MemorySanitizerWiring 装配口径一致）并刷新端口。 */
    public void refresh() {
        if (!(port instanceof MemorySanitizerWiring.LiveSanitizerPort live)) {
            return;
        }
        List<Pattern> patterns = new ArrayList<>(patternProvider.injectionPatterns());
        GuardProperties.Toxicity toxicity = guardProperties.getToxicity();
        if (toxicity != null && toxicity.getFamilies() != null) {
            toxicity.getFamilies().values().forEach(v -> {
                if (v != null) {
                    patterns.addAll(PromptSanitizers.buildPatterns(v));
                }
            });
        }
        live.refreshLive(List.copyOf(patterns));
        log.info("[SanitizerRefresh] 记忆消毒面热更完成: {} 条模式", patterns.size());
    }
}
