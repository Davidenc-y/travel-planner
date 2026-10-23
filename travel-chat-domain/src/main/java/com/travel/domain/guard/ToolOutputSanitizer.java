package com.travel.domain.guard;

import org.springframework.stereotype.Component;

/**
 * BZ-1a 迁移壳：本体已直迁 com.agentic.framework.core.content.ToolOutputSanitizer。
 * 本壳保留 @Component 装配（经壳 provider 的同一正则集），行为逐字节等价；
 * deprecated 供 chat-domain 既有注入面（AttractionFilterAgent/ProfileToolProvider）兼容。
 */
@Deprecated
@Component
public class ToolOutputSanitizer {

    private final InjectionPatternProvider patterns;

    public ToolOutputSanitizer(InjectionPatternProvider patterns) {
        this.patterns = patterns;
    }

    /** 移除面消毒（never ADD）；null/空原样返回。 */
    public String sanitize(String raw) {
        if (raw == null || raw.isEmpty()) {
            return raw;
        }
        return com.travel.common.util.PromptSanitizers.sanitize(raw, patterns.injectionPatterns());
    }
}
