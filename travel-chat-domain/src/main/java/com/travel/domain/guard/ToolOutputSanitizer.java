package com.travel.domain.guard;

import com.travel.common.util.PromptSanitizers;
import org.springframework.stereotype.Component;

/**
 * 工具出口过滤器（BW-1 / E-116）：工具结果进模型上下文前的统一过滤点
 * （正则集与 compose-exit 同源=InjectionPatternProvider 单一提供）。
 *
 * <p>安全关闭方向（E-115）：异常不外抛、保留原文（工具结果为检索/画像等可信源数据，
 * 过滤属纵深防御而非正确性依赖，过滤失败不得阻断工具链）。</p>
 */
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
        return PromptSanitizers.sanitize(raw, patterns.injectionPatterns());
    }
}
