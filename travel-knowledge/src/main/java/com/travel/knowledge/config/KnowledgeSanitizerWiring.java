package com.travel.knowledge.config;

import com.agentic.framework.core.content.ContentSanitizerPort;
import com.agentic.framework.core.content.GuardProperties;
import com.agentic.framework.core.content.PromptSanitizers;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * CL-B1：knowledge 侧消毒 Port 装配——检索出口（/api/v1/rag/search 卡片）
 * 消毒消费 {@link ContentSanitizerPort}（removal-only never-ADD）。
 *
 * <p>chat 面注册先例=MemorySanitizerWiring（@Component @Bean）；knowledge 进程
 * 独立装配同款形态（Binder 绑 agentic.guard=GuardDomainConfig.guardProperties
 * 同构）。预检披露：knowledge committed yml 无注入词键（prompt-injection/toxicity
 * 词面未双面落位）→ patterns 空=sanitize 退化为控制字符剥离面（never-ADD 语义
 * 保证零脏写）；词面双面同步=后续键面批次项，非本单元范围。</p>
 */
@Configuration
public class KnowledgeSanitizerWiring {

    @Bean
    public ContentSanitizerPort contentSanitizerPort(Environment environment) {
        GuardProperties properties = Binder.get(environment)
                .bind("agentic.guard", Bindable.of(GuardProperties.class))
                .orElseGet(GuardProperties::new);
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
        if (toxicity != null && toxicity.getBlockKeywords() != null && !toxicity.getBlockKeywords().isEmpty()) {
            patterns.addAll(PromptSanitizers.buildPatterns(toxicity.getBlockKeywords()));
        }
        return new ContentSanitizerPort(patterns);
    }

    /** CM-C8：三面合成 patterns 直验钩（包可见=单测直验面；机械披露）。 */
    static List<java.util.regex.Pattern> patternsOf(GuardProperties properties) {
        List<java.util.regex.Pattern> patterns = new java.util.ArrayList<>();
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
        if (toxicity != null && toxicity.getBlockKeywords() != null && !toxicity.getBlockKeywords().isEmpty()) {
            patterns.addAll(PromptSanitizers.buildPatterns(toxicity.getBlockKeywords()));
        }
        return patterns;
    }
}
