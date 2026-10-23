package com.travel.domain.guard;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.regex.Pattern;

/**
 * BZ-1a 迁移壳：本体已直迁 com.agentic.framework.core.content.PatternProvider
 * （纯构造器、零 Spring 注解）。本壳保留 @Component+travel.guard.* @Value 装配——词表键属
 * 业务侧（E-126），键迁 agentic.guard.* 与 PatternProvider 改名归 BZ-1b/R4-2；
 * deprecated 供 chat-domain 既有注入面（ChatBudgetStep 等）与本地测试树兼容。
 */
@Deprecated
@Component
public class InjectionPatternProvider {

    /** 角色伪装 token 别名（单源=框架本体；保既有公开引用面）。 */
    public static final List<String> ROLE_TOKENS =
            com.agentic.framework.core.content.PatternProvider.ROLE_TOKENS;

    private final com.agentic.framework.core.content.PatternProvider delegate;

    public InjectionPatternProvider(
            @Value("${travel.guard.prompt-injection.block-keywords:}") String blockKeywordsRaw,
            @Value("${travel.guard.prompt-injection.warn-keywords:}") String warnKeywordsRaw) {
        this.delegate = new com.agentic.framework.core.content.PatternProvider(
                blockKeywordsRaw, warnKeywordsRaw);
    }

    /** 正则集编译（双读缓存语义由框架本体保持）。 */
    public List<Pattern> injectionPatterns() {
        return delegate.injectionPatterns();
    }
}
