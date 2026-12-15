package com.travel.domain.memory;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import com.agentic.framework.core.content.ContentSanitizerPort;
import com.agentic.framework.core.content.GuardProperties;
import com.agentic.framework.core.content.PatternProvider;
import com.agentic.framework.core.content.PromptSanitizers;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Component;

/**
 * CA-audit8/CB-2a：消毒统一装配——防护门卫同一词表（注入 block/warn + 角色 token +
 * 毒性 block）单次编译注册为框架 {@link ContentSanitizerPort}（纯 POJO），消毒
 * 各面统一消费（摘要压缩/校验面 + compose-exit + CB-2b 五残留面）。
 *
 * <p>CB-2a 重构：ROLE_TOKENS 去重——PatternProvider.injectionPatterns() 已含角色
 * token 编译，旧实现在此再加一次=同形 patterns 双重编译（行为无害纯浪费）；现仅
 * 单次编译。R5-2 判例：framework core 零 AutoConfiguration，Port 由本类 @Bean
 * 注册，禁 @ConditionalOnMissingBean。</p>
 *
 * <p>E-126 合规：词表值全业务 yml 持有（travel.guard.* 经 NamespaceBridge 投影），
 * 框架件为纯函数单源；本装配器为业务侧纯接线零词值。</p>
 */
@Component
public class MemorySanitizerWiring {

    @Bean
    ContentSanitizerPort contentSanitizerPort(PatternProvider patternProvider,
                                              GuardProperties guardProperties) {
        // ROLE_TOKENS 已由 injectionPatterns() 单编译内含（CB-2a 去重面）
        List<Pattern> patterns = new ArrayList<>(patternProvider.injectionPatterns());
        GuardProperties.Toxicity toxicity = guardProperties.getToxicity();
        // CT-E2①：族聚合消费（禁双读=blockKeywords 平表面退役）
        if (toxicity != null && toxicity.getFamilies() != null && !toxicity.getFamilies().isEmpty()) {
            java.util.List<String> agg = new java.util.ArrayList<>();
            toxicity.getFamilies().values().forEach(v -> { if (v != null) agg.addAll(v); });
            if (!agg.isEmpty()) {
                patterns.addAll(PromptSanitizers.buildPatterns(agg));
            }
        }
        return new LiveSanitizerPort(patterns);
    }

    /** CY-D5 op5：活词面端口——桥接 protected refreshPatterns 给同包 SanitizerPatternsRefresher。 */
    static class LiveSanitizerPort extends ContentSanitizerPort {
        LiveSanitizerPort(List<Pattern> patterns) {
            super(patterns);
        }

        /** 同包 Refresher 桥接（包私有；内部走 protected refreshPatterns） */
        void refreshLive(List<Pattern> next) {
            refreshPatterns(next);
        }
    }
}
