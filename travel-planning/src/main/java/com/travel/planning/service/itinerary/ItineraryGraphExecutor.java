package com.travel.planning.service.itinerary;

import com.travel.domain.config.ChatBudgetPresets;
import com.travel.domain.memory.longterm.ProfileToolProvider;
import com.travel.domain.trace.TraceAspect;

import com.travel.planning.service.itinerary.ItineraryService;
import com.travel.planning.workflow.SnapshotNodeWrapper;

import com.alibaba.cloud.ai.graph.CompiledGraph;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.RunnableConfig;
import com.travel.common.exception.ItineraryGenerationException;
import com.agentic.framework.workflow.supervisor.TokenUsageInterceptor;
import com.agentic.framework.trace.core.TraceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import com.agentic.framework.core.exec.AgenticExecutors;
import com.agentic.framework.core.exec.LlmCallRunner;

/**
 * M10-1c：行程工作流图执行器（自 ItineraryService 拆出）。
 *
 * <p>职责：StateGraph 阻塞执行统一入口（orTimeout + cancel + 中断语义）与
 * 图外辅助 LLM 调用的硬超时包装（F23/F24/M4-7 修复 4 语义原样保留）。</p>
 */
@Slf4j
@Component
public class ItineraryGraphExecutor {

    /** 工作流整体执行超时（秒）：硬性退出边界。 */
    public static final long MAX_EXECUTION_SECONDS = 300;

    private final TokenUsageInterceptor tokenUsageInterceptor;

    /** W-2c：意图分级预算（缺省自给=内置档；Supervisor 执行器同款模式，未装配 Bean 时零行为差异） */
    private com.travel.domain.config.ChatBudgetPresets chatBudgetPresets =
            new com.travel.domain.config.ChatBudgetPresets();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    // CJ-D5：可见性放宽（包私有→public）机械披露——跨包子包测试 Binder 绑定注入面
    public void setChatBudgetPresets(com.travel.domain.config.ChatBudgetPresets chatBudgetPresets) {
        this.chatBudgetPresets = chatBudgetPresets;
    }

    public ItineraryGraphExecutor(TokenUsageInterceptor tokenUsageInterceptor) {
        this.tokenUsageInterceptor = tokenUsageInterceptor;
    }

    /**
     * 工作流执行专用线程池：使用虚拟线程（Java 21），daemon 且轻量，
     * 与 CompletableFuture.cancel(true) 配合可及时中断 graph.invoke 的阻塞等待。
     */
    private static final ExecutorService WORKFLOW_EXECUTOR =
            AgenticExecutors.createVirtual("planning-graphexecutor-workflow");

    /**
     * M4-8：图执行统一入口（orTimeout 300s + cancel 中断，F23/F24 语义不变）。
     */
    public OverAllState execute(CompiledGraph graph, Map<String, Object> initialState) {
        return execute(graph, initialState, null);
    }

    /**
     * 同上；{@code onUsage} 在图执行结束（成功或失败）时收到本次真实 token 用量，供调用方记每用户配额账。
     *
     * <p>CY 事故修复（2026-12-15）：单次请求用量门不再以“追溯上下文是否在场”为前提。此前 requestId 取自
     * 追溯切面，而切面的切点并不覆盖行程服务——表单路径因此从未装过 token 门（一次请求烧掉 150 万 tokens）。
     * 现在没有追溯上下文就自建 requestId，token 门与调用次数门始终装入。</p>
     */
    public OverAllState execute(CompiledGraph graph, Map<String, Object> initialState,
                                java.util.function.LongConsumer onUsage) {
        CompletableFuture<Optional<OverAllState>> future = null;
        // M14-1c：行程图与 Supervisor 同款 token 采集——追溯在场时复用切面的 requestId 并回写 Holder；
        // 不在场（切面失配/直构）则自建，门的装配不依赖追溯
        String requestId = TraceContext.active()
                && TraceContext.current().requestId != null
                && !TraceContext.current().requestId.isBlank()
                        ? TraceContext.current().requestId : java.util.UUID.randomUUID().toString();
        boolean collectTokens = tokenUsageInterceptor != null;
        if (collectTokens) {
            tokenUsageInterceptor.begin(requestId);
        }
        try {
            // F64/B2：把 userId 写入 RunnableConfig.metadata，供画像工具从 ToolContext 读取
            Object uid = initialState.get("userId");
            // 2026-12-07 实弹修正（F51 同款，行程图）：每次调用使用唯一 threadId，父图检查点按调用隔离。
            // 否则父图默认 MemorySaver + 默认 threadId 会跨调用复用上一轮子 Agent 输出——第二次起的 /generate
            // 四个子代理全部被 DedupSubAgentHook 短路，拿到的是上一次请求的偏好/景点/路线/预算
            //（判例：成都、南京的行程里全是杭州景点，且跨用户复用）。
            RunnableConfig.Builder configBuilder = RunnableConfig.builder()
                    .threadId("itinerary_" + threadKey(initialState, requestId))
                    .addMetadata(com.travel.domain.memory.longterm.ProfileToolProvider.USER_ID_METADATA_KEY,
                            uid == null ? 0L : uid)
                    // M6-51：AgentLlmNode 默认按 metadata("_stream_") 走流式（输出 Flux），
                    // 导致 SnapshotNodeWrapper 快照 payload 泄漏为 "FluxFlatMap"（toString）。
                    // 显式关闭流式 → 节点输出 AssistantMessage，快照可正确归一化业务 JSON。
                    .addMetadata("_stream_", false);
            // T-1（缺口③）：表单路径锚定目的地（ItineraryService.generate 嵌套 runWith 设值）
            // 同点写入 metadata——attraction_search 工具城市约束在行程路径同样生效
            String destination = com.travel.domain.agent.support.DestinationContext.routed();
            if (destination != null && !destination.isBlank()) {
                configBuilder.addMetadata(
                        com.travel.domain.agent.support.DestinationContext.DESTINATION_METADATA_KEY,
                        destination);
            }
            // CY-D7 op1：模型路由载体补全——请求级 model 经 metadata 透传（调用线程上取 current）
            String requestModel = com.agentic.framework.core.context.ModelRoutingContext.current();
            if (requestModel != null && !requestModel.isBlank()) {
                configBuilder.addMetadata(
                        com.agentic.framework.workflow.supervisor.ModelRouteInterceptor.modelKey(),
                        requestModel);
            }
            if (collectTokens) {
                configBuilder.addMetadata(TokenUsageInterceptor.requestIdKey(), requestId);
                // W-2c：行程图接入门限——PLANNING 档上限经 metadata 传给拦截器（跨线程读取）。
                // token 门 + 模型调用次数门；预算档未绑定（直构/测试）不装=零行为
                chatBudgetPresets.resolveIfBound("PLANNING").ifPresent(preset ->
                        configBuilder
                                .addMetadata(TokenUsageInterceptor.budgetMaxTokensKey(), preset.getMaxTokens())
                                .addMetadata(TokenUsageInterceptor.budgetMaxCallsKey(),
                                        TokenUsageInterceptor.modelCallsCapForSteps(preset.getMaxSteps())));
            }
            RunnableConfig config = configBuilder.build();
            future = LlmCallRunner.supplyWithTimeout("planning-graphexecutor-state", WORKFLOW_EXECUTOR,
                    MAX_EXECUTION_SECONDS, TimeUnit.SECONDS, () -> graph.invoke(initialState, config));
            OverAllState state = future.get()
                    .orElseThrow(() -> new ItineraryGenerationException("工作流未返回最终状态"));
            // CY 事故修复（2026-12-15）：撞上单次请求用量门、被拦的节点以降级文本收场时，图仍会“正常”走完——
            // 产物不可用就以 40314 结束（带超限原因），不交给下游的结构守卫变成一句笼统的“生成失败”
            if (collectTokens && state.value("itinerary").isPresent()
                    && com.travel.planning.workflow.ItineraryOutputGuard.rejectReason(
                            state.value("itinerary", "").toString()) != null) {
                com.travel.common.exception.BusinessException capHit = perRequestCapExceeded(
                        usageOf(requestId)[2], tokenUsageInterceptor.peekCalls(requestId));
                if (capHit != null) {
                    throw capHit;
                }
            }
            return state;
        } catch (ExecutionException ee) {
            Throwable cause = ee.getCause();
            if (cause instanceof TimeoutException) {
                // F24 补强：超时后立即 cancel(true) 中断后台 graph.invoke
                if (future != null) {
                    future.cancel(true);
                }
                log.error("工作流执行超时（>{}s）", MAX_EXECUTION_SECONDS);
                throw new ItineraryGenerationException(
                        "行程生成超时（超过 " + MAX_EXECUTION_SECONDS + " 秒），请稍后重试", ee);
            }
            if (cause instanceof RuntimeException re) {
                throw re; // 保留原始异常（含 DashScope 上游错误）
            }
            throw new ItineraryGenerationException(
                    cause != null ? cause.getMessage() : "行程生成失败", ee);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new ItineraryGenerationException("行程生成被中断", ie);
        } finally {
            if (collectTokens) {
                long[] usage = usageOf(requestId);
                tokenUsageInterceptor.endAndGet(requestId);
                if (TraceContext.active()
                        && requestId.equals(TraceContext.current().requestId)) {
                    TraceContext.Holder h = TraceContext.current();
                    h.promptTokens += usage[0];
                    h.completionTokens += usage[1];
                    h.totalTokens += usage[2];
                }
                log.info("[ItineraryTrace] itinerary 图 token 采集: requestId={}, "
                                + "prompt={}, completion={}, total={}",
                        requestId, usage[0], usage[1], usage[2]);
                if (onUsage != null) {
                    onUsage.accept(usage[2]);
                }
            }
        }
    }

    /** 拦截器的用量快照（生产恒非空；替身/异常装配下可能为 null，按 0 处理）。 */
    private long[] usageOf(String requestId) {
        long[] usage = tokenUsageInterceptor.peek(requestId);
        return usage != null ? usage : new long[]{0L, 0L, 0L};
    }

    /**
     * 本次图执行是否撞上单次请求用量门（按拦截器计数对照 PLANNING 档上限判断；须在 endAndGet 之前取数）。
     * 命中返回带原因的 40314 业务异常，否则 null；预算档未绑定=恒 null。
     */
    private com.travel.common.exception.BusinessException perRequestCapExceeded(long usedTokens, long calls) {
        return chatBudgetPresets.resolveIfBound("PLANNING").map(preset -> {
            long capCalls = TokenUsageInterceptor.modelCallsCapForSteps(preset.getMaxSteps());
            String reason;
            if (capCalls > 0 && calls >= capCalls) {
                reason = "模型调用次数达到上限 " + capCalls + " 次";
            } else if (preset.getMaxTokens() > 0 && usedTokens >= preset.getMaxTokens()) {
                reason = "累计用量达到上限 " + preset.getMaxTokens() + " tokens";
            } else {
                return null;
            }
            return com.travel.domain.service.support.ModelQuotaExceptionSupport.turnLimitExceeded(reason);
        }).orElse(null);
    }

    /**
     * 检查点隔离键：任务 id（便于排查）+ 本次调用唯一部分（requestId，没有则随机）。
     * 必须每次调用唯一而不是每任务唯一——同一任务的首次生成与续跑若共用 threadId，续跑会撞上上一次失败运行
     * 留下的检查点（2026-12-07 实弹判例：续跑四个子代理被短路、仍以异常文本被结构守卫拒绝）。
     */
    private static String threadKey(Map<String, Object> initialState, String requestId) {
        Object taskId = initialState == null ? null : initialState.get(SnapshotNodeWrapper.TASK_ID_KEY);
        String invocation = requestId != null && !requestId.isBlank()
                ? requestId : java.util.UUID.randomUUID().toString();
        return taskId != null ? taskId + "_" + invocation : invocation;
    }

    /**
     * M4-7（修复 4）：带硬超时执行辅助 LLM 调用（虚拟线程 + orTimeout + cancel）。
     * 与主工作流同样的超时语义（F23/F24）。
     */
    public <T> T withTimeout(Supplier<T> task, long seconds, String what) {
        CompletableFuture<T> future = LlmCallRunner.supplyWithTimeout(
                "planning-graphexecutor-aux", WORKFLOW_EXECUTOR, seconds, TimeUnit.SECONDS, task);
        try {
            return future.get();
        } catch (ExecutionException ee) {
            Throwable cause = ee.getCause();
            if (cause instanceof TimeoutException) {
                future.cancel(true);
                throw new ItineraryGenerationException(what + "超时（超过 " + seconds + " 秒）", ee);
            }
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            throw new ItineraryGenerationException(
                    what + "失败: " + (cause != null ? cause.getMessage() : "unknown"), ee);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new ItineraryGenerationException(what + "被中断", ie);
        }
    }
}
