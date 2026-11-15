package com.travel.domain.guard;

import com.agentic.framework.gateway.config.AgenticGatewayModelProperties;
import com.agentic.framework.gateway.core.ModelRegistry;
import org.springframework.cloud.context.environment.EnvironmentChangeEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * CO-H1a（修订③①）：models[] 配置热更通道——rebind+diff+条件重建（任意
 * EnvironmentChangeEvent→Binder 重绑 agentic.ai→与现行描述符集 equals 比对→有差异才
 * registry.rebuild+WARN 计数摘要（E-170：models=N enabled=M 计数面）；无差异零动作幂等）。
 *
 * <p>落业务侧=chat-domain（GuardVocabRefreshListener 同包先例；gateway pom 零 spring-cloud
 * 依赖=RefreshEvent 类型编译期依赖不可入框架——架构判例）。不做 origin 过滤（origin=dataId
 * 非键前缀，过滤面脆弱——修订③①）。行为等价红线=无推送零触发（@EventListener 无事件=零动作）。</p>
 */
@Component
public class AgenticModelRefreshListener {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(AgenticModelRefreshListener.class);

    private final ModelRegistry registry;
    private final Environment environment;

    public AgenticModelRefreshListener(ModelRegistry registry, Environment environment) {
        this.registry = registry;
        this.environment = environment;
    }

    @EventListener
    public void onChange(EnvironmentChangeEvent event) {
        try {
            AgenticGatewayModelProperties rebound = Binder.get(environment)
                    .bind("agentic.ai", Bindable.of(AgenticGatewayModelProperties.class))
                    .orElse(null);
            if (rebound == null || rebound.getModelRegistry() == null) {
                return; // agentic.ai 缺失=零动作
            }
            // diff：重建临时描述符集与现行快照比对（有差异才 rebuild——幂等无差异零动作）
            ModelRegistry candidate = new ModelRegistry(rebound.getModelRegistry(), environment);
            Map<String, ?> current = registry.snapshotByKey();
            if (candidate.snapshotByKey().equals(current)) {
                return; // 无差异=零动作（幂等）
            }
            registry.rebuild(rebound.getModelRegistry(), environment);
            long enabled = candidate.snapshotByKey().values().stream()
                    .filter(d -> d.enabled()).count();
            // E-170：计数面（禁词面回显——models/enabled 计数摘要）
            log.warn("[AgenticModelRefresh] models[] 热重建完成: models={}, enabled={}",
                    candidate.snapshotByKey().size(), enabled);
        } catch (Exception e) {
            log.warn("[AgenticModelRefresh] 热重建失败（保持现行表，不拒启）: error={}", e.getMessage());
        }
    }
}
