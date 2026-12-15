package com.agentic.framework.gateway.config;

import com.agentic.framework.gateway.core.ModelDescriptor;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.util.ArrayList;
import java.util.List;

/**
 * BV-5：model circuit and token-budget settings previously supplied by seven
 * inline {@code @Value} expressions in {@code AiGatewayAutoConfiguration}.
 */
@Validated
// 注解保持字面量形态（E-71/E-109 门禁的识别锚）；须与下方 PREFIX 常量相等（E-145b 门禁）
@ConfigurationProperties(prefix = "agentic.ai")
public class AgenticGatewayModelProperties {

    /** 绑定前缀（框架键面单源：宿主经本常量引用，不在业务码里直写 agentic.* 键——E-145）。 */
    public static final String PREFIX = "agentic.ai";

    private final ModelCircuit modelCircuit = new ModelCircuit();
    private final Budget budget = new Budget();
    /** CV-H1②：角色集配置驱动（agentic.ai.roles；缺省 main/light/mid=现行为等价；
     *  首位=primary 角色【ModelRoutingContext 挂接面】；RoleRoutingChatModel 三 bean 结构面不变） */
    private java.util.List<String> roles = java.util.List.of("main", "light", "mid");

    public java.util.List<String> getRoles() {
        return roles;
    }

    public void setRoles(java.util.List<String> roles) {
        this.roles = roles;
    }
    /** BW-9b：注册表承重嵌套（字段名 modelRegistry
     *  经松散绑定=键路径 agentic.ai.model-registry.* 与 record 前缀绑定逐字等值，yml 零变更）。
     *  clamp 语义以 getter 侧保留（原 record compact 构造：models null→空、timeout<=0→120）。 */
    private final Registry modelRegistry = new Registry();

    public ModelCircuit getModelCircuit() {
        return modelCircuit;
    }

    public Budget getBudget() {
        return budget;
    }

    public Registry getModelRegistry() {
        return modelRegistry;
    }

    public static class Registry {
        private boolean enabled;
        private int defaultTimeoutSeconds;
        // CV-H8b②：空注册表放行键（false=enabled 且解析后空表 rebuild fail-fast）
        private boolean allowEmpty = false;
        private List<ModelDescriptor> models = new ArrayList<>();

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        /** CV-H8b②：空注册表放行键。 */
        public boolean isAllowEmpty() {
            return allowEmpty;
        }

        public void setAllowEmpty(boolean allowEmpty) {
            this.allowEmpty = allowEmpty;
        }

        /** clamp 等价：<=0 → 120（原 record compact 构造语义）。 */
        public int getDefaultTimeoutSeconds() {
            return defaultTimeoutSeconds <= 0 ? 120 : defaultTimeoutSeconds;
        }

        public void setDefaultTimeoutSeconds(int defaultTimeoutSeconds) {
            this.defaultTimeoutSeconds = defaultTimeoutSeconds;
        }

        /** clamp 等价：null → 空列表（不可变快照，原 record compact 构造语义）。 */
        public List<ModelDescriptor> getModels() {
            return models == null ? List.of() : List.copyOf(models);
        }

        public void setModels(List<ModelDescriptor> models) {
            this.models = models;
        }
    }

    public static class ModelCircuit {
        private boolean enabled = true;
        @Min(1)
        private int failureThreshold = 5;
        /** BW-8⑥：熔断计数窗口（原 ModelCircuitGuard 内硬编码 60_000） */
        @Min(1)
        private long windowMs = 60_000L;
        @Min(1)
        private long openMs = 60_000L;

        public long getWindowMs() {
            return windowMs;
        }

        public void setWindowMs(long windowMs) {
            this.windowMs = windowMs;
        }

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public int getFailureThreshold() {
            return failureThreshold;
        }

        public void setFailureThreshold(int failureThreshold) {
            this.failureThreshold = failureThreshold;
        }

        public long getOpenMs() {
            return openMs;
        }

        public void setOpenMs(long openMs) {
            this.openMs = openMs;
        }
    }

    public static class Budget {
        private boolean enabled = true;
        /** CV-H1③：业务默认值退役——0=未配置（冷克隆面），LLMBudgetGuard 在 0 时 fail-fast
         *  （业务 yml 须显式值：committed planning yml travel.ai.budget 已有显式 200k/500k） */
        private long dailyTokens = 0L;
        private long hourlyTokens = 0L;
        private boolean redisEnabled;
        /** CY-D7 op3：无 usage 调用的保守估值 tokens（可配；缺省 4000=旧行为逐字节等价） */
        @jakarta.validation.constraints.Min(1)
        private long estimateTokensPerNoUsageCall = 4000L;

        public long getEstimateTokensPerNoUsageCall() {
            return estimateTokensPerNoUsageCall;
        }

        public void setEstimateTokensPerNoUsageCall(long estimateTokensPerNoUsageCall) {
            this.estimateTokensPerNoUsageCall = estimateTokensPerNoUsageCall;
        }

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public long getDailyTokens() {
            return dailyTokens;
        }

        public void setDailyTokens(long dailyTokens) {
            this.dailyTokens = dailyTokens;
        }

        public long getHourlyTokens() {
            return hourlyTokens;
        }

        public void setHourlyTokens(long hourlyTokens) {
            this.hourlyTokens = hourlyTokens;
        }

        public boolean isRedisEnabled() {
            return redisEnabled;
        }

        public void setRedisEnabled(boolean redisEnabled) {
            this.redisEnabled = redisEnabled;
        }
    }
}
