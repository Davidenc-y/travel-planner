package com.agentic.framework.core.content;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 输入防御正则集唯一提供者（BZ-1a 直迁+R4-2 改名）：词汇源=调用方注入的 block/warn
 * 原始串（宿主侧经 agentic.guard.prompt-injection.* 配置桥注入，与宿主输入门同源）+
 * {@link #ROLE_TOKENS}；双读缓存语义保持（volatile 单写多读，竞态下重复编译无害）。
 *
 * <p>中立性：纯构造器注入零 Spring 注解（R4-2）——词表键属业务侧，框架只认原始串。</p>
 */
public class PatternProvider {

    /** 角色伪装 token（大小写不敏感整段移除）。 */
    public static final List<String> ROLE_TOKENS =
            List.of("system:", "assistant:", "user:", "developer:");

    private String blockKeywordsRaw;
    private String warnKeywordsRaw;

    private volatile List<Pattern> patternCache;

    public PatternProvider(String blockKeywordsRaw, String warnKeywordsRaw) {
        this.blockKeywordsRaw = blockKeywordsRaw;
        this.warnKeywordsRaw = warnKeywordsRaw;
    }

    /** CK-C1：热重载面——synchronized 换 raw 源并失效 volatile 缓存（下次读面重编译）。 */
    public synchronized void rebuild(String blockKeywordsRaw, String warnKeywordsRaw) {
        this.blockKeywordsRaw = blockKeywordsRaw;
        this.warnKeywordsRaw = warnKeywordsRaw;
        this.patternCache = null;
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
                        // CJ-D2 裁决：本链关键词侧镜像 normalize（=其唯一消费链 ToolOutputSanitizer 的输入面，
                        // 方案铁律保持不动）——normalizeForMatch 会使多词关键词在空格保留输入上失配（ZwTest 活体证据）；
                        // E-159 对称=按链配对，非全局一律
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
