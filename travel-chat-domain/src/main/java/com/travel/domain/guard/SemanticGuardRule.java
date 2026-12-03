package com.travel.domain.guard;

import com.agentic.framework.core.content.GuardCategory;
import com.agentic.framework.core.content.GuardProperties;
import com.agentic.framework.core.content.GuardResult;
import com.agentic.framework.core.content.GuardRule;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import org.springframework.ai.chat.model.ChatModel;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * CW-E5b：模型判别层（默认关）——触发词命中且长度 ≤ maxChars 时调 lightModel 二元判定；
 * harm=true → deny(TOXICITY,"semantic")；超时/异常/预算用尽 → ALLOW（onError 面）。
 * 开启需用户授权（每条触发输入 +1 次 light 调用）。
 */
@Slf4j
@Order(60)
@Component
public class SemanticGuardRule implements GuardRule, GuardVocabRefreshListener.StagedReload {

    /** 判别开关（默认 false=零调用零拦截；CW 审计修复：业务类遵循 E-145 改读 travel.guard.semantic.*）。 */
    @Value("${travel.guard.semantic.enabled:false}")
    private boolean enabled = false;

    /** 触发词（普通疑问词，非敏感）。 */
    @Value("${travel.guard.semantic.trigger-words:怎么,如何,方法,制作,配方,教我,哪里能买,能不能,可以吗}")
    private List<String> triggerWords = List.of(
            "怎么", "如何", "方法", "制作", "配方", "教我", "哪里能买", "能不能", "可以吗");

    /** 输入长度帽（超长不判别=allow）。 */
    @Value("${travel.guard.semantic.max-chars:512}")
    private int maxChars = 512;

    /** 单次判定超时（ms）。 */
    @Value("${travel.guard.semantic.timeout-ms:1500}")
    private long timeoutMs = 1500;

    /** 每日预算（进程内计数；用尽=allow）。 */
    @Value("${travel.guard.semantic.budget-per-day:2000}")
    private int budgetPerDay = 2000;

    /** 异常面（固定 ALLOW；本拍无第二态）。 */
    @Value("${travel.guard.semantic.on-error:ALLOW}")
    private String onError = "ALLOW";

    private final ChatModel lightModel;

    /** 进程内预算计数（重置归审计段实弹面；本拍只上限制）。 */
    private final AtomicLong usedToday = new AtomicLong();

    public SemanticGuardRule(@Qualifier("lightModel") ChatModel lightModel) {
        this.lightModel = lightModel;
    }

    @Override
    public String name() {
        return "semantic";
    }

    @Override
    public GuardResult check(String userId, String input) {
        if (!enabled || input == null || input.isBlank()) {
            return GuardResult.allow();
        }
        if (input.length() > maxChars) {
            return GuardResult.allow();
        }
        String lower = input.toLowerCase();
        boolean triggered = triggerWords != null && triggerWords.stream()
                .anyMatch(w -> w != null && !w.isBlank() && lower.contains(w.toLowerCase()));
        if (!triggered) {
            return GuardResult.allow();
        }
        if (usedToday.get() >= budgetPerDay) {
            log.warn("[SemanticGuard] budget exhausted (allow): userId={}", userId);
            return GuardResult.allow();
        }
        usedToday.incrementAndGet();
        try {
            var f = java.util.concurrent.CompletableFuture.supplyAsync(
                    () -> lightModel.call(guardPrompt(input)));
            String resp = f.get(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
            String json = com.travel.common.util.AgentOutputUtils.extractJson(resp);
            if (json != null && json.contains("true")) {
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
        // semantic 键独立（不在 GuardProperties 面）；热更面=本拍只承载启动值（回滚=键 false）
    }

    @Override
    public Runnable stageReload(GuardProperties props) {
        return () -> {
            // no-op（键面独立）
        };
    }
}
