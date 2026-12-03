package com.agentic.framework.gateway.refresh;

import com.agentic.framework.gateway.config.AgenticGatewayModelProperties;
import com.agentic.framework.gateway.core.ModelRegistry;
import org.springframework.cloud.context.environment.EnvironmentChangeEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;

import java.util.Map;

/**
 * CO-H1a（修订③①）：models[] 配置热更通道——rebind+diff+条件重建（任意
 * EnvironmentChangeEvent→Binder 重绑 agentic.ai→与现行描述符集 equals 比对→有差异才
 * registry.rebuild+WARN 计数摘要（E-170：models=N enabled=M 计数面）；无差异零动作幂等）。
 *
 * <p>CT-D4 框架化迁移（原 travel-chat-domain/com.travel.domain.guard.AgenticModelRefreshListener，
 * 逻辑逐字平移；注册形态 @Component→refresh 包 auto-config 条件装配——
 * 防宿主双监听双 rebuild：chat-domain 原类同 commit 删除=迁移非复制）。
 * knowledge 进程自动获得热更（gateway 在其 classpath）；stream-gateway 无 gateway 依赖
 * 不受影响（auto-config ConditionalOnClass 字符串形守卫零加载）。</p>
 *
 * <p>不做 origin 过滤（origin=dataId 非键前缀，过滤面脆弱——修订③①）。
 * 行为等价红线=无推送零触发（@EventListener 无事件=零动作）。</p>
 */
public class ModelRegistryRefreshListener {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(ModelRegistryRefreshListener.class);

    private final ModelRegistry registry;
    private final Environment environment;
    // CV-H8c③④：工厂（evictStale）/活 properties（阈值比对面）/熔断守卫（reconfigure）
    private final org.springframework.beans.factory.ObjectProvider<com.agentic.framework.gateway.core.ChatModelFactory> factory;
    private final org.springframework.beans.factory.ObjectProvider<com.agentic.framework.gateway.config.AgenticGatewayModelProperties> liveProps;
    private final org.springframework.beans.factory.ObjectProvider<com.agentic.framework.gateway.guard.ModelCircuitGuard> circuitGuard;
    /** CW 审计修复（CW-H4 遗漏接线）：同步驱逐陈旧 EmbeddingModel 缓存。 */
    private final org.springframework.beans.factory.ObjectProvider<com.agentic.framework.gateway.core.EmbeddingModelFactory> embeddingFactory;

    public ModelRegistryRefreshListener(ModelRegistry registry, Environment environment,
                                        org.springframework.beans.factory.ObjectProvider<com.agentic.framework.gateway.core.ChatModelFactory> factory,
                                        org.springframework.beans.factory.ObjectProvider<com.agentic.framework.gateway.config.AgenticGatewayModelProperties> liveProps,
                                        org.springframework.beans.factory.ObjectProvider<com.agentic.framework.gateway.guard.ModelCircuitGuard> circuitGuard) {
        this(registry, environment, factory, liveProps, circuitGuard, null);
    }

    public ModelRegistryRefreshListener(ModelRegistry registry, Environment environment,
                                        org.springframework.beans.factory.ObjectProvider<com.agentic.framework.gateway.core.ChatModelFactory> factory,
                                        org.springframework.beans.factory.ObjectProvider<com.agentic.framework.gateway.config.AgenticGatewayModelProperties> liveProps,
                                        org.springframework.beans.factory.ObjectProvider<com.agentic.framework.gateway.guard.ModelCircuitGuard> circuitGuard,
                                        org.springframework.beans.factory.ObjectProvider<com.agentic.framework.gateway.core.EmbeddingModelFactory> embeddingFactory) {
        this.registry = registry;
        this.environment = environment;
        this.factory = factory;
        this.liveProps = liveProps;
        this.circuitGuard = circuitGuard;
        this.embeddingFactory = embeddingFactory;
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
            // CV-H8c④：熔断阈值随刷新（无差异早退之前——阈值变化独立于描述符集）
            applyCircuitThresholdsIfChanged(rebound);

            // diff：重建临时描述符集与现行快照比对（有差异才 rebuild——幂等无差异零动作；CW-H6 角色集仅启动期生效）
            ModelRegistry candidate = new ModelRegistry(rebound.getModelRegistry(), environment);
            Map<String, ?> current = registry.snapshotByKey();
            if (candidate.snapshotByKey().equals(current)) {
                return; // 无差异=零动作（幂等）
            }
            registry.rebuild(rebound.getModelRegistry(), environment);
            // CV-H8c③：重建后清理陈旧模型实例（cache 退役通道）
            com.agentic.framework.gateway.core.ChatModelFactory f = factory.getIfAvailable();
            if (f != null) {
                f.evictStale(registry.snapshotByKey());
            }
            com.agentic.framework.gateway.core.EmbeddingModelFactory ef =
                    embeddingFactory == null ? null : embeddingFactory.getIfAvailable();
            if (ef != null) {
                ef.evictStale(new java.util.HashSet<>(registry.snapshotByKey().values()));
            }
            long enabled = candidate.snapshotByKey().values().stream()
                    .filter(d -> d.enabled()).count();
            // E-170：计数面（禁词面回显——models/enabled 计数摘要）
            log.warn("[AgenticModelRefresh] models[] 热重建完成: models={}, enabled={}",
                    candidate.snapshotByKey().size(), enabled);
        } catch (Exception e) {
            log.warn("[AgenticModelRefresh] 热重建失败（保持现行表，不拒启）: error={}", e.getMessage());
        }
    }

    /** CV-H8c④：ModelCircuit 三阈值比对，有差异→reconfigure 整表换新+写回 liveProps。 */
    private void applyCircuitThresholdsIfChanged(com.agentic.framework.gateway.config.AgenticGatewayModelProperties rebound) {
        com.agentic.framework.gateway.config.AgenticGatewayModelProperties live =
                liveProps != null ? liveProps.getIfAvailable() : null;
        com.agentic.framework.gateway.guard.ModelCircuitGuard guard =
                circuitGuard != null ? circuitGuard.getIfAvailable() : null;
        if (live == null || guard == null || rebound.getModelCircuit() == null
                || live.getModelCircuit() == null) {
            return;
        }
        var r = rebound.getModelCircuit();
        var l = live.getModelCircuit();
        if (r.getFailureThreshold() != l.getFailureThreshold()
                || r.getWindowMs() != l.getWindowMs()
                || r.getOpenMs() != l.getOpenMs()) {
            guard.reconfigure(r.getFailureThreshold(), r.getWindowMs(), r.getOpenMs());
            l.setFailureThreshold(r.getFailureThreshold());
            l.setWindowMs(r.getWindowMs());
            l.setOpenMs(r.getOpenMs());
        }
    }
}
