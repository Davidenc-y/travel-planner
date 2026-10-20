package com.travel.domain.guard;

import com.travel.common.util.PromptSanitizers;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 输入防御正则集唯一提供者（BW-1）：词汇源=travel.guard.prompt-injection.block/warn-keywords
 * （yml 单源，与 PromptInjectionRule/L3 用户输入门同源）+ ROLE_TOKENS；
 * 双读缓存语义与 ChatBudgetStep 原实现一致（volatile 单写多读，竞态下重复编译无害）。
 */
@Component
public class InjectionPatternProvider {

    /** 角色伪装 token（BT-7a 同表；大小写不敏感整段移除。公开引用=ChatBudgetStep 包私有别名保测试锚） */
    public static final List<String> ROLE_TOKENS =
            List.of("system:", "assistant:", "user:", "developer:");

    private final String blockKeywordsRaw;
    private final String warnKeywordsRaw;

    private volatile List<Pattern> patternCache;

    public InjectionPatternProvider(
            @Value("${travel.guard.prompt-injection.block-keywords:}") String blockKeywordsRaw,
            @Value("${travel.guard.prompt-injection.warn-keywords:}") String warnKeywordsRaw) {
        this.blockKeywordsRaw = blockKeywordsRaw;
        this.warnKeywordsRaw = warnKeywordsRaw;
    }

    /** 正则集编译（双读缓存）：block+warn 词表解析合并 ROLE_TOKENS 后统一字面量编译；空缺省=仅角色 token。 */
    public List<Pattern> injectionPatterns() {
        List<Pattern> cached = patternCache;
        if (cached != null) {
            return cached;
        }
        List<String> kws = new ArrayList<>();
        for (String src : new String[]{blockKeywordsRaw, warnKeywordsRaw}) {
            if (src != null && !src.isBlank()) {
                for (String kw : src.split(",")) {
                    if (!kw.isBlank()) {
                        kws.add(kw.trim());
                    }
                }
            }
        }
        kws.addAll(ROLE_TOKENS);
        cached = PromptSanitizers.buildPatterns(kws);
        patternCache = cached;
        return cached;
    }
}
