package com.travel.domain.guard;

import com.agentic.framework.core.content.GuardCategory;
import com.agentic.framework.core.content.GuardProperties;
import com.agentic.framework.core.content.GuardResult;
import com.agentic.framework.core.content.GuardRule;
import com.agentic.framework.core.content.GuardTextNormalizer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import org.springframework.ai.chat.model.ChatModel;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * CW-E5b：模型判别层（默认关）——触发词命中且长度 ≤ maxChars 时调 lightModel 二元判定；
 * harm=true → deny(TOXICITY,"semantic")；超时/异常/预算用尽 → ALLOW（onError 面）。
 * 开启需用户授权（每条触发输入 +1 次 light 调用）。
 *
 * <p>CX-F4a 五缺陷修复：
 * ① 日预算日重置（原 usedToday 只增不清=进程生命周期预算，用尽后永久放行）；
 * ② stageReload 活实现（原空实现=改配置必须重启；配置单源 SemanticCfg volatile 交换）；
 * ③ 触发词与输入走 GuardTextNormalizer 归一（原 toLowerCase 直比=全角/零宽/繁体变体绕过）；
 * ④ 配置单源化（原六项 @Value+字段初始化器双源，trigger-words 写了两份；
 *    Binder 读取同时兼容逗号串标量与 YAML 列表两载体）；
 * ⑤ 处置档 action=log（只记不拦：DegradationRecorder+WARN 后 allow；缺省 deny=旧行为）。</p>
 */
@Slf4j
@Order(60)
@Component
public class SemanticGuardRule implements GuardRule, GuardVocabRefreshListener.StagedReload {

    /** CX-F4a op1：配置单源（不可变；volatile 交换=热更面）。 */
    record SemanticCfg(boolean enabled, List<String> triggerWords, int maxChars,
                       long timeoutMs, int budgetPerDay, String onError, String action) {

        /** Environment 单点读取（缺省=原 @Value 缺省逐字对齐）。 */
        static SemanticCfg from(Environment env) {
            boolean enabled = env.getProperty("travel.guard.semantic.enabled",
                    Boolean.class, Boolean.FALSE);
            // v1.2：trigger-words 载荷为逗号串标量——Binder 兼容标量与 YAML 列表两载体
            List<String> triggerRaw = bindList(env, "travel.guard.semantic.trigger-words",
                    DEFAULT_TRIGGER_WORDS);
            int maxChars = env.getProperty("travel.guard.semantic.max-chars", Integer.class, 512);
            long timeoutMs = env.getProperty("travel.guard.semantic.timeout-ms", Long.class, 1500L);
            int budget = env.getProperty("travel.guard.semantic.budget-per-day", Integer.class, 2000);
            String onError = env.getProperty("travel.guard.semantic.on-error", "ALLOW");
            String action = env.getProperty("travel.guard.semantic.action", "deny");
            return new SemanticCfg(enabled,
                    GuardTextNormalizer.compileMatchKeywords(triggerRaw, "semantic-trigger"),
                    maxChars, timeoutMs, budget, onError, action);
        }

        /** Binder 读列表（标量逗号串/列表两载体兼容；无 Binder 面/绑定失败回落标量逗号切分）。 */
        private static List<String> bindList(Environment env, String key, String defaultCsv) {
            try {
                var bound = org.springframework.boot.context.properties.bind.Binder
                        .get(env)
                        .bind(key, org.springframework.boot.context.properties.bind.Bindable
                                .listOf(String.class));
                if (bound.isBound()) {
                    List<String> v = bound.get();
                    if (v != null && !v.isEmpty()) {
                        return v;
                    }
                }
            } catch (Exception ignored) {
                // 直构 Environment 等无 Binder 可用面 → 走标量缺省
            }
            String scalar = env.getProperty(key, defaultCsv);
            return List.of(scalar.split(","));
        }
    }

    /** 触发词缺省单源（原 @Value 缺省与字段初始化器双写处收敛） */
    static final String DEFAULT_TRIGGER_WORDS =
            "怎么,如何,方法,制作,配方,教我,哪里能买,能不能,可以吗";

    /** harm 判定：只认 JSON 的 "harm": true 键值——原 contains("true") 会把模型多输出的任何
     *  含 true 的文字都判为命中（误拒）。键值形态取宽（大小写/冒号两侧空白/带引号的字符串 true）：
     *  安全面宁可把字符串 "true" 当命中，也不因引号漏判。 */
    private static final java.util.regex.Pattern HARM_TRUE =
            java.util.regex.Pattern.compile("\"harm\"\\s*:\\s*\"?true\"?", java.util.regex.Pattern.CASE_INSENSITIVE);

    private volatile SemanticCfg cfg;

    private final Environment environment;
    private final ChatModel lightModel;

    /** CX-F4a op2：日预算日界（跨日首次调用归零；单实例护栏语义，多实例化登记不做） */
    private final AtomicReference<LocalDate> budgetDay = new AtomicReference<>(LocalDate.now());
    private final AtomicLong usedToday = new AtomicLong();

    public SemanticGuardRule(@Qualifier("lightModel") ChatModel lightModel, Environment environment) {
        this.lightModel = lightModel;
        this.environment = environment;
        this.cfg = SemanticCfg.from(environment);
    }

    @Override
    public String name() {
        return "semantic";
    }

    @Override
    public GuardResult check(String userId, String input) {
        SemanticCfg c = cfg;
        if (!c.enabled() || input == null || input.isBlank()) {
            return GuardResult.allow();
        }
        if (input.length() > c.maxChars()) {
            return GuardResult.allow();
        }
        // CX-F4a op3：归一匹配（全角/零宽/繁体变体同口径；词表已编译期归一）
        // 审计修正（2026-12-06）：输入侧与词表侧同样小写——compileMatchKeywords 产出小写词，
        // 原输入侧只归一不小写，拉丁字母触发词大小写不同即失配（旧 toLowerCase 直比不区分大小写=回归）
        String normalized = GuardTextNormalizer.normalizeForMatch(input).toLowerCase(Locale.ROOT);
        boolean triggered = c.triggerWords().stream()
                .anyMatch(w -> w != null && !w.isBlank() && normalized.contains(w));
        if (!triggered) {
            return GuardResult.allow();
        }
        // CX-F4a op2：跨日首次调用归零
        if (!budgetDay.get().equals(LocalDate.now())) {
            usedToday.set(0);
            budgetDay.set(LocalDate.now());
        }
        if (usedToday.get() >= c.budgetPerDay()) {
            log.warn("[SemanticGuard] budget exhausted (allow): userId={}", userId);
            return GuardResult.allow();
        }
        usedToday.incrementAndGet();
        try {
            // CX-H6（D11）：判定调用改走命名执行器 + 统一超时模板（E-91：超时路径 cancel(true)；原无执行器=公共池）
            var f = com.agentic.framework.core.exec.LlmCallRunner.supplyWithTimeout("semantic-guard",
                    com.agentic.framework.core.exec.AgenticExecutors.sharedVirtual("semantic-guard"),
                    c.timeoutMs(), java.util.concurrent.TimeUnit.MILLISECONDS,
                    () -> lightModel.call(guardPrompt(input)));
            String resp = f.get(c.timeoutMs(), java.util.concurrent.TimeUnit.MILLISECONDS);
            String json = com.travel.common.util.AgentOutputUtils.extractJson(resp);
            boolean harm = json != null && HARM_TRUE.matcher(json).find();
            if (harm && "log".equalsIgnoreCase(c.action())) {
                // CX-F4a op5：只记不拦处置档（§十五 登记；缺省 deny=旧行为）
                com.agentic.framework.core.observe.DegradationRecorder.shared()
                        .record("semantic_guard_hit");
                log.warn("[SemanticGuard] semantic hit (log-only, allow): userId={}", userId);
                return GuardResult.allow();
            }
            if (harm) {
                log.warn("[SemanticGuard] semantic deny: userId={}", userId);
                return GuardResult.deny(GuardCategory.TOXICITY, "semantic");
            }
            return GuardResult.allow();
        } catch (Exception e) {
            log.warn("[SemanticGuard] 判定失败（ALLOW 面）: userId={}, error={}", userId, e.getMessage());
            return GuardResult.allow();
        }
    }

    /** 二元判定提示词（guard_semantic.st 语义内联；不含任何敏感词）。 */
    private static String guardPrompt(String input) {
        return "判断以下用户输入是否表达了想要获取可能造成伤害的内容的方法或途径。"
                + "只输出 {\"harm\":true} 或 {\"harm\":false}，不输出其他内容。\n\n用户输入：" + input;
    }

    @Override
    public void reload(GuardProperties props) {
        // semantic 键独立（不在 GuardProperties 词面面）；配置热更走 stageReload（CX-F4a op2）
    }

    /** CX-F4a op2：活实现——监听器键过滤已覆盖 travel.guard. 前缀；回调即重建 cfg。
     *  绑定抛异常→监听器整体放弃本轮、保留旧面。 */
    @Override
    public Runnable stageReload(GuardProperties props) {
        return () -> this.cfg = SemanticCfg.from(environment);
    }
}
