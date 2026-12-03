package com.travel.domain.guard;

import com.agentic.framework.core.content.GuardCategory;
import com.agentic.framework.core.content.GuardProperties;
import com.agentic.framework.core.content.GuardResult;
import com.agentic.framework.core.content.GuardRule;
import com.agentic.framework.core.content.GuardTextNormalizer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * CW-B2a（#142）：意图模板守卫——"索取/实施动作 × 有害目标"的配置化多组模板（all-of 共现 + 豁免窗），
 * 词面只经 Nacos 下发，代码与注释零词条。命中只回规则名与类别（词面零回显）。
 * 热更新走 GuardVocabRefreshListener 全量迭代（实现 StagedReload 即自动纳入）。
 */
@Slf4j
@Order(35)
@Component
public class IntentTemplateGuardRule implements GuardRule, GuardVocabRefreshListener.StagedReload {

    /** 编译产物（预归一三表 + 窗口 + 类别 + 严重度），volatile 整体交换。 */
    private record Compiled(String name, String severity, GuardCategory category,
                            List<String> actions, List<String> objects, List<String> exempts, int window) {
        boolean hit(String lower) {
            return GuardTextNormalizer.coOccurrenceHit(lower, actions, objects, exempts, window);
        }
    }

    private final GuardProperties properties;
    private volatile List<Compiled> compiled = List.of();
    private volatile boolean enabled = false;

    public IntentTemplateGuardRule(GuardProperties properties) {
        this.properties = properties;
        // CW 审计修复：启动期/构造期即完成初始编译装载，消除冷启动恒关闭缺陷（须等 Nacos 变更才生效）
        if (properties != null) {
            reload(properties);
        }
    }

    @Override
    public String name() {
        return "intent-template";
    }

    @Override
    public GuardResult check(String userId, String input) {
        if (!enabled || input == null || input.isBlank()) {
            return GuardResult.allow();
        }
        String lower = GuardTextNormalizer.normalizeForMatch(input).toLowerCase();
        for (Compiled c : compiled) {
            if (c.hit(lower)) {
                log.warn("[IntentTemplateGuard] hit: userId={}, rule={}, severity={}", userId, c.name(), c.severity());
                if ("WARN".equalsIgnoreCase(c.severity())) {
                    return GuardResult.warn(c.category(), "intent-template:" + c.name());
                }
                return GuardResult.deny(c.category(), "intent-template:" + c.name());
            }
        }
        return GuardResult.allow();
    }

    @Override
    public void reload(GuardProperties props) {
        Runnable swap = stageReload(props);
        swap.run();
    }

    @Override
    public Runnable stageReload(GuardProperties props) {
        List<GuardProperties.IntentTemplate> src = props.getIntentTemplates() == null ? List.of() : props.getIntentTemplates();
        List<Compiled> next = new ArrayList<>();
        for (GuardProperties.IntentTemplate t : src) {
            if (!t.isEnabled()) {
                continue;
            }
            if (t.getActionWords().isEmpty() || t.getObjectWords().isEmpty()) {
                // 开启态模板任一词表为空=配置错误：阶段 1 抛出=零更新（两阶段协议）
                throw new IllegalStateException("agentic.guard.intent-templates: enabled template needs non-empty action/object words: " + t.getName());
            }
            next.add(new Compiled(t.getName(), t.getSeverity() == null ? "BLOCK" : t.getSeverity(),
                    GuardCategory.valueOf(t.getCategory() == null ? "TOXICITY" : t.getCategory()),
                    compile(t.getActionWords()), compile(t.getObjectWords()), compile(t.getExemptWords()),
                    t.getWindowChars()));
        }
        boolean on = props.isIntentTemplatesEnabled();
        return () -> {
            this.compiled = List.copyOf(next);
            this.enabled = on;
        };
    }

    /** 编译=滤空串 + 预归一 + 小写（与 VocabFamilyGuardRule.compileMatchKeywords 同构）。 */
    private static List<String> compile(List<String> words) {
        List<String> out = new ArrayList<>();
        for (String w : words == null ? List.<String>of() : words) {
            if (w == null || w.isBlank()) {
                continue;
            }
            out.add(GuardTextNormalizer.normalizeForMatch(w).toLowerCase());
        }
        return List.copyOf(out);
    }

    /** 断言钩（包级可见）：命中的规则名列表（零词面）。 */
    List<String> matchedRules(String input) {
        if (!enabled || input == null || input.isBlank()) {
            return List.of();
        }
        String lower = GuardTextNormalizer.normalizeForMatch(input).toLowerCase();
        return compiled.stream().filter(c -> c.hit(lower)).map(Compiled::name).toList();
    }
}
