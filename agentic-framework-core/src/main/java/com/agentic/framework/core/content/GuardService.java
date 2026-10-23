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
        for (GuardRule rule : rules) {
            GuardResult r = rule.check(userId, input);
            if (!r.allowed()) {
                return r;
            }
        }
        return GuardResult.allow();
    }
}
