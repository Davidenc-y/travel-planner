package com.agentic.framework.core.content;

import java.util.List;

/**
 * 防护服务入口（BZ-1b 直迁，判定语义与宿主原实现逐字节等价）：
 * 顺序执行启用规则，任一拒绝即拒绝。总开关关闭时全部放行（回滚语义）。
 *
 * <p>中立性：纯构造器注入零 Spring 注解——装配（@Bean）与开关键均属业务侧。</p>
 */
public class GuardService {

    private final GuardProperties properties;
    private final List<GuardRule> rules;

    public GuardService(GuardProperties properties, List<GuardRule> rules) {
        this.properties = properties;
        this.rules = rules;
    }

    public GuardResult check(String userId, String input) {
        if (!properties.isEnabled()) {
            return GuardResult.allow();
        }
        // CW 审计修复：顺序执行全部规则——任一拒绝即立即返回（安全优先）；
        // 无拒绝时保留首个 WARN（allowed=true 且 category!=null）返回给调用方计数，不再被后续 allow 吞掉。
        GuardResult firstWarn = null;
        for (GuardRule rule : rules) {
            GuardResult r = rule.check(userId, input);
            if (!r.allowed()) {
                return r;
            }
            if (firstWarn == null && r.category() != null) {
                firstWarn = r;
            }
        }
        return firstWarn != null ? firstWarn : GuardResult.allow();
    }
}
