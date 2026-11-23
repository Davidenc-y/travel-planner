package com.travel.knowledge.config;

import com.agentic.framework.core.content.ContentSanitizerPort;
import com.agentic.framework.core.content.GuardProperties;
import com.agentic.framework.core.content.PromptSanitizers;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * CL-B1：knowledge 侧消毒 Port 装配——检索出口（/api/v1/rag/search 卡片）
 * 消费 {@link ContentSanitizerPort}（removal-only never-ADD）。
 *
 * <p>chat 面注册先例=MemorySanitizerWiring（@Component @Bean）；knowledge 进程
 * 独立装配同款形态（Binder 绑 agentic.guard=GuardDomainConfig.guardProperties
 * 同构）。CM-C8 起词面三面落位（prompt-injection block+warn/toxicity 族面）。</p>
 *
 * <p>CT-audit1（P0）：E2-① 族拆退役平表 toxicity.block-keywords 后本面仍消费
 * getBlockKeywords()=毒性词面在 knowledge 消毒链静默降级（判例㉙"键面迁移须同轮
 * 镜像全部下游"在 wiring 面复发）。修复=族聚合消费（ToxicityRule:72-88 同构），
 * 平表面不再读取（禁双读=E2 裁决）；@Bean 与 patternsOf 统一单源（原双份重复
 * 逻辑收敛）。</p>
 */
@Configuration
public class KnowledgeSanitizerWiring {

    /** CO-E3：GuardProperties 绑定段上提 core.FrameworkCoreGuardAutoConfiguration——
     *  本面改注入 core bean（@ConditionalOnMissingBean 双保险下 core 提供）；业务段
     *  （patterns 构建=词表面）保留。 */
    @Bean
    public ContentSanitizerPort contentSanitizerPort(GuardProperties properties) {
        return new ContentSanitizerPort(patternsOf(properties));
    }

    /** CM-C8：三面合成 patterns 直验钩（包可见=单测直验面；机械披露）。 */
    static List<Pattern> patternsOf(GuardProperties properties) {
        List<Pattern> patterns = new ArrayList<>();
        GuardProperties.PromptInjection injection = properties.getPromptInjection();
        if (injection != null) {
            if (injection.getBlockKeywords() != null && !injection.getBlockKeywords().isEmpty()) {
                patterns.addAll(PromptSanitizers.buildPatterns(injection.getBlockKeywords()));
            }
            if (injection.getWarnKeywords() != null && !injection.getWarnKeywords().isEmpty()) {
                patterns.addAll(PromptSanitizers.buildPatterns(injection.getWarnKeywords()));
            }
        }
        GuardProperties.Toxicity toxicity = properties.getToxicity();
        if (toxicity != null) {
            // CT-audit1：族面聚合（CT-E2① 结构）；平表 block-keywords 已退役禁读。
            Map<String, List<String>> families = toxicity.getFamilies();
            if (families != null) {
                for (List<String> words : families.values()) {
                    if (words != null && !words.isEmpty()) {
                        patterns.addAll(PromptSanitizers.buildPatterns(words));
                    }
                }
            }
        }
        return patterns;
    }
}
