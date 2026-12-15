package com.travel.domain.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * S-C2：意图分级预算 presets（方案 01 §S-C/C-3；§八④ 授权新键组 travel.chat.budget-presets）。
 *
 * <p>档位语义（方案定值方向，具体数值为本实现标定、yml 可整体覆盖）：
 * CHAT/PROFILE/FUNCTIONAL 紧、PLANNING/REFINE 标准、RECALL 宽。
 * 消费方（C-2b 接线）：supervisor 墙钟覆盖（F23 全局预算保险丝语义）与
 * TokenUsageInterceptor maxTokens 门；超限走既有 QuotaShortCircuit 通道。</p>
 *
 * <p>yml 缺省=内置默认档（键全量给出，与默认值一致）；若 yml 只覆盖部分意图，
 * 整组替换后缺失意图经 {@link #resolve} 回落 PLANNING 标准档（防误配过宽）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Component
@ConfigurationProperties(prefix = "travel.chat")
public class ChatBudgetPresets {

    /** CJ-D5：yml 单源（travel.chat.budget-presets 六档 committed；码内 defaultPresets() 副本删——
     *  resolve 空= fail-fast 含键路径提示，yml 已 committed 正常启动无感）。 */
    private Map<String, BudgetPreset> budgetPresets = new LinkedHashMap<>();


    public void setBudgetPresets(Map<String, BudgetPreset> budgetPresets) {
        this.budgetPresets = budgetPresets;
    }

    /** 解析意图档；null/未知意图回落 PLANNING 标准档（防误配过宽）。
     *  CJ-D5：词表空（yml 未装载/直 new 未绑定）=fail-fast（键路径提示；正常 Spring 启动六档 committed 无感）。 */
    public BudgetPreset resolve(String intent) {
        if (budgetPresets == null || budgetPresets.isEmpty()) {
            throw new IllegalStateException(
                    "travel.chat.budget-presets 未绑定（yml 六档 committed 载体在 application-chat.yml；"
                            + "直构造场景须经 Binder 绑定或注入 bean）");
        }
        if (intent == null || intent.isBlank()) {
            return standard();
        }
        BudgetPreset preset = budgetPresets.get(intent.trim().toUpperCase());
        return preset != null ? preset : standard();
    }

    private BudgetPreset standard() {
        BudgetPreset preset = budgetPresets.get("PLANNING");
        // 兜底值与 committed yml 的 PLANNING 档同值（防误配过宽）；Parity 测试锁两处一致（2026-12-15 追加轮随 yml 上调到 96k）
        return preset != null ? preset : new BudgetPreset(8, 45_000L, 96_000);
    }

    /**
     * 同 {@link #resolve}，但预算档未绑定（yml 未装载、直构）时返回 empty 而不是抛错——
     * 给“有则装、无则不装”的调用面用（单次请求用量门）。
     */
    public java.util.Optional<BudgetPreset> resolveIfBound(String intent) {
        if (budgetPresets == null || budgetPresets.isEmpty()) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(resolve(intent));
    }

    /**
     * S-C2c + CJ-D5：墙钟 clamp 改实例方法（bean 注入面——com.travel.domain.agent.executors.AbstractSupervisorExecutor.budgetPresets
     * 已有 @Autowired(required=false) 注入，Graph/Stream 同款；yml 覆盖对实例路径生效）。
     * **intent 未分类（null/空）→ 原样返回**（只紧不松，E-33 式）。
     */
    public long clampWallSeconds(String intent, long existingSeconds) {
        if (intent == null || intent.isBlank()) {
            return existingSeconds;
        }
        BudgetPreset preset = budgetPresets.get(intent.trim().toUpperCase());
        if (preset == null) {
            return existingSeconds;
        }
        return Math.min(preset.getWallMs() / 1000L, existingSeconds);
    }

    /** 单意图预算档（maxSteps=图步上限；wallMs=墙钟上限；maxTokens=token 门）。 */
    public static final class BudgetPreset {

        private int maxSteps;
        private long wallMs;
        private int maxTokens;

        public BudgetPreset() {
        }

        public BudgetPreset(int maxSteps, long wallMs, int maxTokens) {
            this.maxSteps = maxSteps;
            this.wallMs = wallMs;
            this.maxTokens = maxTokens;
        }

        public int getMaxSteps() {
            return maxSteps;
        }

        public void setMaxSteps(int maxSteps) {
            this.maxSteps = maxSteps;
        }

        public long getWallMs() {
            return wallMs;
        }

        public void setWallMs(long wallMs) {
            this.wallMs = wallMs;
        }

        public int getMaxTokens() {
            return maxTokens;
        }

        public void setMaxTokens(int maxTokens) {
            this.maxTokens = maxTokens;
        }
    }
}
