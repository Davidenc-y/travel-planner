package com.agentic.framework.gateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * BV-5：model circuit and token-budget settings previously supplied by seven
 * inline {@code @Value} expressions in {@code AiGatewayAutoConfiguration}.
 */
@ConfigurationProperties(prefix = "agentic.ai")
public class AgenticGatewayModelProperties {

    private final ModelCircuit modelCircuit = new ModelCircuit();
    private final Budget budget = new Budget();

    public ModelCircuit getModelCircuit() {
        return modelCircuit;
    }

    public Budget getBudget() {
        return budget;
    }

    public static class ModelCircuit {
        private boolean enabled = true;
        private int failureThreshold = 5;
        private long openMs = 60_000L;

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
