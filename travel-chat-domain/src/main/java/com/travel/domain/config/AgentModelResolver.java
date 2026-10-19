package com.travel.domain.config;

import com.alibaba.cloud.ai.graph.agent.interceptor.ModelInterceptor;
import com.travel.domain.agent.RateLimitDegradeInterceptor;
import com.travel.domain.agent.RateLimitRetryChatModel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * BV-5：single point for agent model-role resolution and resilience decoration.
 */
@Slf4j
@Component
public class AgentModelResolver {

    private final ChatModel mainModel;
    private final ChatModel lightModel;
    private final AgentModelBindingsProperties bindings;
    private ChatModel midModel;

    @Value("${travel.chat.rate-limit.retry-delays-ms:2000,5000}")
    private String retryDelays = "2000,5000";

    public AgentModelResolver(
            @Qualifier("chatModel") ChatModel mainModel,
            @Qualifier("lightModel") ChatModel lightModel,
            AgentModelBindingsProperties bindings) {
        this.mainModel = mainModel;
        this.lightModel = lightModel;
        this.bindings = bindings;
    }

    /** Optional rollback path: LegacyModelFallbackConfig does not provide a mid bean. */
    @Autowired(required = false)
    @Qualifier("midModel")
    void setMidModel(ChatModel midModel) {
        this.midModel = midModel;
    }

    /** Resolve role and apply the BU-2 retry decorator uniformly. */
    public ChatModel decorated(String agentName) {
        String role = bindings.roleFor(agentName);
        log.info("[AgentModelResolver] agent={}, role={}", agentName, role);
        long[] delays = parseRetryDelays(retryDelays);
        return new RateLimitRetryChatModel(resolve(agentName, role), delays[0], delays[1]);
    }

    /** Per-node degradation remains limited to the two light-tolerant agents. */
    public ModelInterceptor degradeInterceptor(String agentName) {
        if ("preference_analysis".equals(agentName)) {
            return new RateLimitDegradeInterceptor(
                    RateLimitDegradeInterceptor.DegradeMode.PREFERENCE);
        }
        if ("budget_estimation".equals(agentName)) {
            return new RateLimitDegradeInterceptor(
                    RateLimitDegradeInterceptor.DegradeMode.BUDGET);
        }
        return null;
    }

    String roleOf(String agentName) {
        return bindings.roleFor(agentName);
    }

    private ChatModel resolve(String agentName, String role) {
        return switch (role) {
            case "light" -> lightModel;
            case "mid" -> {
                if (midModel == null) {
                    log.warn("[AgentModelResolver] mid model unavailable for {}, fallback to main",
                            agentName);
                    yield mainModel;
                }
                yield midModel;
            }
            default -> mainModel;
        };
    }

    static long[] parseRetryDelays(String raw) {
        long[] defaults = {2_000L, 5_000L};
        if (raw == null || raw.isBlank()) {
            return defaults;
        }
        String[] parts = raw.split(",");
        if (parts.length < 2) {
            return defaults;
        }
        try {
            long first = Long.parseLong(parts[0].trim());
            long second = Long.parseLong(parts[1].trim());
            return first > 0 && second > 0 ? new long[]{first, second} : defaults;
        } catch (NumberFormatException e) {
            return defaults;
        }
    }

    long[] retryDelaysForTest() {
        return parseRetryDelays(retryDelays);
    }
}
