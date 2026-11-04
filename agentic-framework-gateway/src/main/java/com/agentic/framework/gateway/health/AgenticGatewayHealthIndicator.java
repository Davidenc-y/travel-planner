package com.agentic.framework.gateway.health;

import com.agentic.framework.gateway.core.ModelRegistry;
import com.agentic.framework.gateway.guard.ModelCircuitGuard;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;

import java.util.List;
import java.util.Map;

/**
 * CJ-C5：网关 Agentic 健康指示器——模型注册表快照非空 → UP（detail=count+guard 状态面），
 * 空/缺 bean → DOWN detail "model-registry empty"。
 *
 * <p>gate 条件（装配侧）：@ConditionalOnClass(HealthIndicator)（actuator optional 缺席=零装配）
 * +@ConditionalOnProperty agentic.gateway.enabled（宿主总开关）。缺 ModelRegistry bean=DOWN
 * （gateway 主链必需件缺席属真异常面，与 cache 指示器 unknown 语义分域——registry 缺席=
 * 模型路由不可用）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public class AgenticGatewayHealthIndicator implements HealthIndicator {

    private final ObjectProvider<ModelRegistry> registryProvider;
    private final ObjectProvider<ModelCircuitGuard> guardProvider;

    public AgenticGatewayHealthIndicator(ObjectProvider<ModelRegistry> registryProvider,
                                         ObjectProvider<ModelCircuitGuard> guardProvider) {
        this.registryProvider = registryProvider;
        this.guardProvider = guardProvider;
    }

    @Override
    public Health health() {
        ModelRegistry registry = registryProvider.getIfAvailable();
        if (registry == null) {
            return Health.down().withDetail("reason", "model-registry empty").build();
        }
        try {
            List<com.agentic.framework.gateway.core.ModelSummary> models = registry.snapshot();
            if (models == null || models.isEmpty()) {
                return Health.down().withDetail("reason", "model-registry empty").build();
            }
            // CK-E3：非空但 enabled 计数=0（apiKeyEnv 全缺→全 disabled）→ DOWN（不拒启，
            // 可观测面承载 ModelRegistry 启动 ERROR；disabled+WARN 语义保留）。
            long enabledCount = models.stream()
                    .filter(com.agentic.framework.gateway.core.ModelSummary::enabled).count();
            if (enabledCount == 0) {
                return Health.down().withDetail("reason", "no enabled models")
                        .withDetail("models", models.size()).build();
            }
            Health.Builder builder = Health.up().withDetail("models", models.size());
            ModelCircuitGuard guard = guardProvider.getIfAvailable();
            if (guard != null) {
                List<String> keys = models.stream()
                        .map(com.agentic.framework.gateway.core.ModelSummary::key).toList();
                Map<String, String> states = guard.snapshotStates(keys);
                builder.withDetail("circuitStates", states == null ? Map.of() : states);
            }
            return builder.build();
        } catch (Exception ex) {
            return Health.down(ex).build();
        }
    }
}
