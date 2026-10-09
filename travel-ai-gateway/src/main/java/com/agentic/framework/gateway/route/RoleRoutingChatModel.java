package com.agentic.framework.gateway.route;

import com.agentic.framework.gateway.core.ChatModelFactory;
import com.agentic.framework.gateway.core.ModelDescriptor;
import com.agentic.framework.gateway.core.ModelRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;

/**
 * M7：角色路由代理（方案 B 核心）。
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
@Slf4j
public final class RoleRoutingChatModel implements ChatModel {

    private final String role;
    private final ModelRegistry registry;
    private final ChatModelFactory factory;
    private final ModelCircuitGuard circuitGuard;
    /** E-55：LLM token 预算硬闸（null=关闭态直通——旧构造兼容） */
    private final LLMBudgetGuard budgetGuard;

    public RoleRoutingChatModel(String role, ModelRegistry registry, ChatModelFactory factory) {
        this(role, registry, factory, new ModelCircuitGuard(false, 5, 60_000), null);
    }

    public RoleRoutingChatModel(String role, ModelRegistry registry, ChatModelFactory factory,
                                ModelCircuitGuard circuitGuard) {
        this(role, registry, factory, circuitGuard, null);
    }

    public RoleRoutingChatModel(String role, ModelRegistry registry, ChatModelFactory factory,
                                ModelCircuitGuard circuitGuard, LLMBudgetGuard budgetGuard) {
        this.role = role;
        this.registry = registry;
        this.factory = factory;
        this.circuitGuard = circuitGuard == null
                ? new ModelCircuitGuard(false, 5, 60_000) : circuitGuard;
        this.budgetGuard = budgetGuard;
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        ModelDescriptor descriptor = resolveDescriptor(prompt);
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
        ModelDescriptor descriptor = resolveDescriptor(prompt);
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
                    .doFinally(signal -> budgetGuard.recordAfterCall(lastUsage.get()));
        }
        return protectedFlux;
    }

    /** D1/D3/D5/D6 落地：options > context(main) > 角色默认。 */
    private ModelDescriptor resolveDescriptor(Prompt prompt) {
        String fromOptions = prompt.getOptions() != null ? prompt.getOptions().getModel() : null;
        String fromContext = "main".equals(role) ? ModelRoutingContext.current() : null;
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

    public String role() {
        return role;
    }

    @Override
    public ChatOptions getDefaultOptions() {
        // 路由代理无固定默认参数：defaultOptions 语义由目标模型描述符承载
        return null;
    }
}
