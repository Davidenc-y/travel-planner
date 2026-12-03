package com.agentic.framework.workflow.supervisor;

import com.alibaba.cloud.ai.graph.agent.interceptor.ModelCallHandler;
import com.alibaba.cloud.ai.graph.agent.interceptor.ModelInterceptor;
import com.alibaba.cloud.ai.graph.agent.interceptor.ModelRequest;
import com.alibaba.cloud.ai.graph.agent.interceptor.ModelResponse;
import com.agentic.framework.core.context.ModelRoutingContext;
import com.agentic.framework.trace.core.TraceGateway;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.model.tool.DefaultToolCallingChatOptions;
import reactor.core.publisher.Flux;

import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * M7 Batch 2（T13，Level 2）：图流路径的模型路由拦截器。
 *
 * <p>图流（Reactor 异步线程）ThreadLocal 不可靠，改为经 RunnableConfig.metadata
 * 传播模型 key（仿 TokenUsageInterceptor.requestIdKey() 通道）：</p>
 * <ul>
 *   <li>SupervisorStreamExecutor 写入 {@link #modelKey()}；</li>
 *   <li>本拦截器在模型调用线程用 {@link ModelRoutingContext#runWith} 包裹
 *     {@code handler.call(request)}（比改写 request.options 更安全——避免
 *     DashScope/OpenAI options 类型耦合，探针已证两路均可行）；</li>
 *   <li>调用后把实际路由模型经 {@link ModelRouteTracker} 记录（T14）。</li>
 * </ul>
 * 无 MODEL_KEY / 无 requestId 时直通，行为与迁移前逐字节等价。
 */
@Slf4j
@RequiredArgsConstructor
public class ModelRouteInterceptor extends ModelInterceptor {

    /**
     * RunnableConfig metadata 中传递模型 key 的键（仿 turnCancellationKey()）。
     * BM-1b（E-100）：ns 拼接（大写形态，ns 派生拼接；缺省 ns 字节等价性凭证由 Nacos 快照与退役规程承载；
     * ns 单源复用 {@link TokenUsageInterceptor} 包内 holder）。
     */
    public static String modelKey() {
        return TokenUsageInterceptor.nsHolder().getNamespace()
                .toUpperCase(java.util.Locale.ROOT) + "_MODEL_KEY";
    }

    private final TraceGateway traceGateway;

    @Override
    public String getName() {
        return "modelRouteInterceptor";
    }

    @Override
    public ModelResponse interceptModel(ModelRequest request, ModelCallHandler handler) {
        Map<String, Object> context = request.getContext();
        if (context == null) {
            return handler.call(request);
        }
        Object modelValue = context.get(modelKey());
        if (!(modelValue instanceof String model) || model.isBlank()) {
            return handler.call(request);
        }
        // CW-H6：每请求覆盖只作用 main——路由角色为 light/mid 时不写入 options（保留 metadata/ThreadLocal 记录）
        Object roleVal = context.get("role");
        boolean isAuxRole = roleVal instanceof String rs
                && ("light".equalsIgnoreCase(rs) || "mid".equalsIgnoreCase(rs));
        if (!isAuxRole) {
            applyModelToOptions(request, model);
        }
        AtomicReference<String> routedRef = new AtomicReference<>();
        ModelResponse response = ModelRoutingContext.runWith(model, () -> {
            // 同步/阻塞路径：模型调用发生在 handler.call 内，runWith 直接覆盖
            ModelResponse r = handler.call(request);
            routedRef.set(ModelRoutingContext.routed());
            return r;
        });
        // M8-9k：图流 Reactor 流式路径的模型调用延迟到订阅时执行
        // （DefaultStreamResponseSpec.chatResponse() = Flux.deferContextual）；
        // runWith 在 Flux 创建后即清理 ThreadLocal，且 doOnSubscribe 回调晚于上游
        // 懒执行——必须用 Flux.defer 在每次订阅时、上游执行前注入 ThreadLocal，
        // doFinally 清理并补记实际路由模型（trace 不再失真）。
        if (response != null && response.getMessage() instanceof Flux<?> flux) {
            return new ModelResponse(Flux.defer(() -> {
                ModelRoutingContext.set(model);
                routedRef.set(null);
                return flux.doFinally(signal -> {
                    routedRef.set(ModelRoutingContext.routed());
                    ModelRoutingContext.clear();
                    recordRouted(request, routedRef.get());
                });
            }));
        }
        recordRouted(request, routedRef.get());
        return response;
    }

    /** 请求级模型写入 options（Spring AI 通用 ChatOptions.model，不绑定具体 Provider）。 */
    private static void applyModelToOptions(ModelRequest request, String model) {
        try {
            if (request.getOptions() instanceof DefaultToolCallingChatOptions mutable) {
                mutable.setModel(model);
            }
        } catch (Exception e) {
            log.warn("[ModelRoute] 请求 options 改写模型失败，依赖 ThreadLocal 通道: {}", e.getMessage());
        }
    }

    /** 消费 requestId 侧信道，把实际路由模型写入追溯（MI-4：经 trace/TraceGateway 收编）。 */
    private void recordRouted(ModelRequest request, String routed) {
        if (routed == null || request == null || request.getContext() == null) {
            return;
        }
        Object requestIdValue = request.getContext().get(TokenUsageInterceptor.requestIdKey());
        if (requestIdValue instanceof String requestId) {
            traceGateway.record(requestId, routed);
        }
    }
}
