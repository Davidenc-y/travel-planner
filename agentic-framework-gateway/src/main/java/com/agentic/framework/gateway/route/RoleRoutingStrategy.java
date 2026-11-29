package com.agentic.framework.gateway.route;

import com.agentic.framework.gateway.core.ModelDescriptor;
import com.agentic.framework.gateway.core.ModelRegistry;
import com.agentic.framework.gateway.spi.ModelRoutingContext;
import com.agentic.framework.gateway.spi.RoutingStrategy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.prompt.Prompt;

/**
 * BI-2：角色路由决策（自 RoleRoutingChatModel 拆出，{@link RoutingStrategy} 唯一生产
 * implements——E-81 ≥1 活化铁律）。门面（RoleRoutingChatModel）保留 ChatModel 执行面，
 * 路由决策面收敛至此：options &gt; context(main) &gt; 角色默认（D1/D3/D5/D6 语义逐字保留）。
 *
 * <p>无状态（仅持 registry 引用），可安全多实例共享。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
public class RoleRoutingStrategy implements RoutingStrategy {

    private final ModelRegistry registry;

    public RoleRoutingStrategy(ModelRegistry registry) {
        this.registry = registry;
    }

    @Override
    public String name() {
        return "roleRouting";
    }

    @Override
    public String route(String role, Prompt prompt) {
        return resolveDescriptor(role, prompt).key();
    }

    /** 门面内部面：返回完整描述符供 factory.obtain（同模块实现面，不经 SPI）。 */
    public ModelDescriptor resolveDescriptor(String role, Prompt prompt) {
        String fromOptions = prompt.getOptions() != null ? prompt.getOptions().getModel() : null;
        String fromContext = registry.isPrimaryRole(role) ? ModelRoutingContext.current() : null;
        String target = fromOptions != null
                ? fromOptions
                : (fromContext != null ? fromContext : registry.defaultOf(role).key());
        // M8-9k：请求级模型生效时的可观测点（fromContext/fromOptions 命中即打印）
        if (fromContext != null || fromOptions != null) {
            log.info("[RoleRouting] role={}, optionsModel={}, contextModel={}, target={}",
                    role, fromOptions, fromContext, target);
        }
        ModelDescriptor descriptor = registry.requireSelectable(target);
        ModelRoutingContext.recordRouted(descriptor.key());
        return descriptor;
    }
}
