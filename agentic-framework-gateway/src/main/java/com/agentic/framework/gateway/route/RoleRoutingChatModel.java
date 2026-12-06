package com.agentic.framework.gateway.route;

import com.agentic.framework.gateway.core.ChatModelFactory;
import com.agentic.framework.gateway.core.ModelDescriptor;
import com.agentic.framework.gateway.core.ModelRegistry;
import com.agentic.framework.gateway.guard.LLMBudgetGuard;
import com.agentic.framework.gateway.guard.ModelCircuitGuard;
import com.agentic.framework.gateway.spi.RoutingStrategy;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;

/**
 * M7：角色路由代理（方案 B 核心）——BI-2 起为路由门面：执行面（守卫+委托）留此，
 * 路由决策面拆至 {@link RoleRoutingStrategy}（public 面逐字未动，修订 P2 标准委托形态）。
 *
 * <p>实现 {@link ChatModel}，两个实例分别注册为 {@code chatModel}(@Primary) 与
 * {@code lightModel} Bean；Agent 构建期绑定的是该稳定代理，运行期按以下顺序委托：</p>
 * <ol>
 *   <li>Prompt 显式 options.model（Level 2 拦截器注入 / 未来调用点显式传参）；</li>
 *   <li>请求级上下文（仅 main 角色消费，D3）；</li>
 *   <li>注册表角色默认模型。</li>
 * </ol>
 * 未注册/未启用/不可选的目标 → {@link com.agentic.framework.gateway.core.GatewayException}
 * （D6：入口快速失败，不静默回退）。</p>
 */
public final class RoleRoutingChatModel implements ChatModel {

    private final String role;
    private final ChatModelFactory factory;
    private final ModelCircuitGuard circuitGuard;
    /** E-55：LLM token 预算硬闸（null=关闭态直通——旧构造兼容） */
    private final LLMBudgetGuard budgetGuard;
    /** BI-2/CL-D1：路由决策策略 SPI（无状态可共享；可插拔面=接口类型非具体类）。 */
    private final RoutingStrategy routing;

/* CL-D1：registry 形态三参/四参旧构造已删（全仓零调用者 grep 实锚；便捷面=RoutingStrategy 三参）。 */

    /** CL-D1：SPI 可插拔面激活——RoutingStrategy 构造注入（registry 直构移除；
     *  生产装配=AutoConfig 传 roleRoutingStrategy bean；测试=注入桩/自定义 strategy）。 */
    public RoleRoutingChatModel(String role, RoutingStrategy routing, ChatModelFactory factory,
                                ModelCircuitGuard circuitGuard, LLMBudgetGuard budgetGuard) {
        this.role = role;
        this.routing = routing;
        this.factory = factory;
        this.circuitGuard = circuitGuard == null
                ? new ModelCircuitGuard(false, 5, 60_000, 60_000) : circuitGuard;
        this.budgetGuard = budgetGuard;
    }

    /** 便捷构造（策略显式传，registry 直构形态退役）。 */
    public RoleRoutingChatModel(String role, RoutingStrategy routing, ChatModelFactory factory) {
        this(role, routing, factory, null, null);
    }

    /** 便捷构造（守卫显式面——CircuitTest 形态）。 */
    public RoleRoutingChatModel(String role, RoutingStrategy routing, ChatModelFactory factory,
                                ModelCircuitGuard circuitGuard) {
        this(role, routing, factory, circuitGuard, null);
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        ModelDescriptor descriptor = routing.resolveDescriptor(role, prompt);
        if (budgetGuard != null) {
            budgetGuard.checkBeforeCall();
        }
        ChatResponse response = circuitGuard.call(descriptor.key(),
                () -> factory.obtain(descriptor).call(prompt));
        if (budgetGuard != null && response != null && response.getMetadata() != null
                && response.getMetadata().getUsage() != null) {
            budgetGuard.recordAfterCall(
                    response.getMetadata().getUsage().getTotalTokens() == null ? null
                            : Long.valueOf(response.getMetadata().getUsage().getTotalTokens()));
        }
        return response;
    }

    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        ModelDescriptor descriptor = routing.resolveDescriptor(role, prompt);
        if (budgetGuard != null) {
            budgetGuard.checkBeforeCall();
        }
        @SuppressWarnings("unchecked")
        Flux<ChatResponse> protectedFlux = (Flux<ChatResponse>) circuitGuard.stream(
                descriptor.key(), () -> factory.obtain(descriptor).stream(prompt));
        if (budgetGuard != null) {
            // AR-2：usage 在流式 chunk 间会重复出现（末 chunk 或逐 chunk 回填），逐 chunk
            // 记账会把一次调用虚增百倍（2026-09-30 实弹：真实 1,342 记成 687,216）；
            // 改为仅捕获最后一个非空 usage，终止时单次记账（无 usage 回填 4,000 保守估值）。
            java.util.concurrent.atomic.AtomicReference<Long> lastUsage =
                    new java.util.concurrent.atomic.AtomicReference<>();
            protectedFlux = protectedFlux
                    .doOnNext(r -> {
                        if (r != null && r.getMetadata() != null && r.getMetadata().getUsage() != null
                                && r.getMetadata().getUsage().getTotalTokens() != null) {
                            lastUsage.set(Long.valueOf(r.getMetadata().getUsage().getTotalTokens()));
                        }
                    })
                    // CX-B4（B-2）：取消终止信号进分账面（主账本语义不变）
                    .doFinally(signal -> budgetGuard.recordAfterCall(lastUsage.get(),
                            signal == reactor.core.publisher.SignalType.CANCEL));
        }
        return protectedFlux;
    }

    public String role() {
        return role;
    }

    @Override
    public ChatOptions getDefaultOptions() {
        // 路由代理无固定默认参数：defaultOptions 语义由目标模型描述符承载
        return null;
    }
}
