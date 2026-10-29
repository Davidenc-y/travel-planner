package com.agentic.framework.core.content;

/**
 * 工具出口过滤器（BZ-1a 直迁，行为与宿主原实现逐字节等价）：工具结果进模型上下文前的
 * 统一过滤点（正则集与宿主输入门同源={@link PatternProvider} 单一提供）。
 *
 * <p>安全关闭方向：异常不外抛、保留原文（工具结果为检索/画像等可信源数据，
 * 过滤属纵深防御而非正确性依赖，过滤失败不得阻断工具链）。</p>
 *
 * <p>中立性：纯构造器注入零 Spring 注解。</p>
 */
public class ToolOutputSanitizer {

    private final PatternProvider patterns;

    public ToolOutputSanitizer(PatternProvider patterns) {
        this.patterns = patterns;
    }

    /** 移除面消毒（never ADD）；null/空原样返回。
     * CH-B3：零宽剥离前置（U+200B~D/FEFF 不再流入 prompt 绑定输出）；危险短语匹配
     * 仍由 {@link PromptSanitizers} 的 NFKC 匹配副本承担（CA-1a 语义不变）。 */
    public String sanitize(String raw) {
        if (raw == null || raw.isEmpty()) {
            return raw;
        }
        return PromptSanitizers.sanitize(GuardTextNormalizer.normalize(raw), patterns.injectionPatterns());
    }
}
