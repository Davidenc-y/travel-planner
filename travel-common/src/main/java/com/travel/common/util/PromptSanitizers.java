package com.travel.common.util;

import java.util.List;
import java.util.regex.Pattern;

/**
 * BZ-1a 迁移壳：本体已直迁 com.agentic.framework.core.content.PromptSanitizers（方法体逐字节等价）。
 * 本壳 deprecated 保留=既有 import 面与本地测试树兼容；主消费面随 BZ-1b 收口后由审计段评估去壳。
 */
@Deprecated
public final class PromptSanitizers {

    private PromptSanitizers() {
    }

    public static List<Pattern> buildPatterns(List<String> keywords) {
        return com.agentic.framework.core.content.PromptSanitizers.buildPatterns(keywords);
    }

    public static String sanitize(String raw, List<Pattern> patterns) {
        return com.agentic.framework.core.content.PromptSanitizers.sanitize(raw, patterns);
    }
}
