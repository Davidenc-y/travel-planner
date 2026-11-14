package com.agentic.framework.gateway.spi;

import org.springframework.ai.chat.prompt.Prompt;

/**
 * BI-2：模型路由 SPI（E-81；参照 Spring Cloud RouteLocator——路由决策与执行面分离）。
 *
 * <p>CN-H2 单实现裁定（2026-11-14）：生产唯一实现={@code route.RoleRoutingStrategy}
 * （角色路由）——单实现为设计态而非待扩展态，新增实现须先裁定消费面（防推测面漂移）。
 * 消费方注入
 * {@code Map<String,RoutingStrategy>} 后按 {@link #name()} business key re-key
 * （E-72 两步：Spring beanName 键→name() 业务键；GatewayAutoConfig 提供已 re-key 的
 * 收集点 Bean）。fallback 缺省 null=无静默回退，入口快速失败（D6 语义）。</p>
 *
 * <p>CB-3d 预留面标注：当前生产消费面为零（零 Map 注入点亲验）——扩展点保留不删
 * （零消费≠死代码，SPI 面在案）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public interface RoutingStrategy {

    /** SPI 业务键（E-72 re-key 源；同一实现多实例共享键，实现切换不破坏消费方）。 */
    String name();

    /** 路由决策：角色+请求级 prompt → 目标模型键（实现方负责解析规则；守卫面不在本 SPI）。 */
    String route(String role, Prompt prompt);

    /** 路由失败时的回退模型键（缺省 null=无回退，快速失败）。 */
    default String fallback() {
        return null;
    }

    /** CL-D1：决策+描述符一体面（消费侧 circuitGuard/factory 链需要完整 descriptor；
     *  缺省委托 {@link #route(String, org.springframework.ai.chat.prompt.Prompt)} 由注册表解析，
     *  实现方可覆写为直返缓存的 descriptor）。 */
    default com.agentic.framework.gateway.core.ModelDescriptor resolveDescriptor(String role,
            org.springframework.ai.chat.prompt.Prompt prompt) {
        return null;
    }
}
