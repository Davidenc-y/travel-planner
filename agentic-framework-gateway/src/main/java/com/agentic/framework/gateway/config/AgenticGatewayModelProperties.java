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
@ConfigurationProperties(prefix = "agentic.ai")
public class AgenticGatewayModelProperties {

    private final ModelCircuit modelCircuit = new ModelCircuit();
    private final Budget budget = new Budget();
    /** BW-9b：注册表承重嵌套（原 @Deprecated record ModelProperties；字段名 modelRegistry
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
        private List<ModelDescriptor> models = new ArrayList<>();

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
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
        private long dailyTokens = 3_000_000L;
        private long hourlyTokens = 600_000L;
        private boolean redisEnabled;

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
