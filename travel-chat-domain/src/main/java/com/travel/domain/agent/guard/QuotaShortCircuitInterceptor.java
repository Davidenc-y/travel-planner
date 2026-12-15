package com.travel.domain.agent.guard;
import com.travel.domain.agent.executors.SupervisorGraphExecutor;
import com.travel.domain.agent.executors.SupervisorStreamExecutor;
import com.travel.domain.agent.executors.AbstractSupervisorExecutor;
import com.travel.domain.agent.executors.DirectAnswerExecutor;
import com.travel.domain.agent.executors.StreamRouteSupport;
import com.travel.domain.agent.render.SupervisorResponseFormatter;
import com.travel.domain.agent.render.TravelSupervisorResponseRenderer;
import com.travel.domain.agent.render.SupervisorResponseSupport;
import com.travel.domain.agent.render.SectionLabels;
import com.travel.domain.agent.guard.RateLimitDegradeInterceptor;
import com.travel.domain.agent.guard.CircuitExemptions;
import com.travel.domain.agent.support.PlanningHeuristics;
import com.travel.domain.agent.support.DestinationContext;
import com.travel.domain.agent.support.DoneKeys;
import com.agentic.framework.core.content.UserFence;
import com.travel.domain.agent.support.DegradeMarkers;
import com.travel.domain.agent.TravelSupervisorAgent;
import com.travel.domain.agent.AbstractReactSubAgent;

import com.travel.domain.service.support.ModelQuotaExceptionSupport;

import com.agentic.framework.workflow.supervisor.TokenUsageInterceptor;
import com.agentic.framework.workflow.supervisor.QuotaTripwire;
import com.agentic.framework.workflow.supervisor.ModelRouteInterceptor;
import com.alibaba.cloud.ai.graph.agent.interceptor.ModelCallHandler;
import com.alibaba.cloud.ai.graph.agent.interceptor.ModelInterceptor;
import com.alibaba.cloud.ai.graph.agent.interceptor.ModelRequest;
import com.alibaba.cloud.ai.graph.agent.interceptor.ModelResponse;
import com.travel.common.exception.BusinessException;
import com.travel.common.exception.ErrorCode;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

/**
 * M8-9m：模型额度不足短路拦截器（请求级 Tripwire 的图流集成点）。
 *
 * <p>职责单一：只做“检查/置位/短路”，不参与模型路由（ModelRouteInterceptor）
 * 与 token 采集（TokenUsageInterceptor）。注册为拦截器链最外层
 * （{@code interceptors(token, route, quota)}），保证：</p>
 * <ul>
 *   <li>调用前：本请求已触发额度不足 → 直接抛 40303，不再发起 HTTP；</li>
 *   <li>调用后（同步异常 / 流式 Flux onError）：识别 403+quota 并置位，
 *     后续并发节点立即短路；</li>
 *   <li>非额度错误不置位（超时/5xx/429 等走既有重试/熔断语义，行为不变）。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public final class QuotaShortCircuitInterceptor extends ModelInterceptor {

    private final QuotaTripwire quotaTripwire;

    /** 单次请求用量门的计数来源（未装配=门关闭，行为同旧；宿主恒有该 Bean）。 */
    private TokenUsageInterceptor tokenUsageInterceptor;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setTokenUsageInterceptor(TokenUsageInterceptor tokenUsageInterceptor) {
        this.tokenUsageInterceptor = tokenUsageInterceptor;
    }

    @Override
    public String getName() {
        return "quotaShortCircuitInterceptor";
    }

    @Override
    public ModelResponse interceptModel(ModelRequest request, ModelCallHandler handler) {
        String scope = scopeOf(request);
        // 先于绊线判定：越线后的第一次调用给出准确原因（40314），否则会被笼统归成“额度不足”
        enforcePerRequestCaps(request);
        if (scope != null && quotaTripwire.isTripped(scope)) {
            log.warn("[QuotaShortCircuit] 本轮已触发额度不足，短路后续模型调用: scope={}", scope);
            // 无 cause 的业务异常：ChatService 侧按 40303 统一升级为带模型名文案
            throw new BusinessException(ErrorCode.MODEL_QUOTA_EXCEEDED.code(),
                    ErrorCode.MODEL_QUOTA_EXCEEDED.message());
        }
        try {
            ModelResponse response = handler.call(request);
            // 图流流式路径：403 在 Flux 订阅/消费时以 onError 出现（非 handler.call 抛出）
            if (response != null && response.getMessage() instanceof Flux<?> flux) {
                return new ModelResponse(flux.doOnError(err -> tripIfQuota(scope, err)));
            }
            return response;
        } catch (Exception e) {
            tripIfQuota(scope, e);
            throw e;
        }
    }

    /** 命中额度不足才置位；其余异常原样放行（不改变既有失败语义）。 */
    private void tripIfQuota(String scope, Throwable e) {
        if (scope != null && ModelQuotaExceptionSupport.isModelQuotaExceeded(e)) {
            quotaTripwire.trip(scope);
            log.warn("[QuotaShortCircuit] 模型额度不足，本轮后续模型调用将短路: scope={}", scope);
        }
    }

    /**
     * 单次请求用量门（调用前）：本次请求的模型调用次数或累计 token 已达上限 → 40314，不再发起调用。
     * 上限经 RunnableConfig metadata 传入（token 门={@link TokenUsageInterceptor#budgetMaxTokensKey()}，
     * 次数门={@link TokenUsageInterceptor#budgetMaxCallsKey()}）；任一未写、非正数或计数来源未装配
     * 一律静默跳过（关闭态等价）。本门只看“已在手的量”，越线那一次调用本身照常完成——
     * 所以它挡的是循环失控（很多次便宜调用），不是把正常轮次掐断在半路。
     */
    void enforcePerRequestCaps(ModelRequest request) {
        if (tokenUsageInterceptor == null || request == null || request.getContext() == null) {
            return;
        }
        if (!(request.getContext().get(TokenUsageInterceptor.requestIdKey()) instanceof String requestId)
                || requestId.isBlank()) {
            return;
        }
        Long capCalls = positiveNumberOf(request.getContext().get(TokenUsageInterceptor.budgetMaxCallsKey()));
        Long capTokens = positiveNumberOf(request.getContext().get(TokenUsageInterceptor.budgetMaxTokensKey()));
        if (capCalls == null && capTokens == null) {
            return;
        }
        long calls = tokenUsageInterceptor.peekCalls(requestId);
        long used = tokenUsageInterceptor.peek(requestId)[2];
        String reason;
        if (capCalls != null && calls >= capCalls) {
            reason = "模型调用次数达到上限 " + capCalls + " 次";
        } else if (capTokens != null && used >= capTokens) {
            reason = "累计用量达到上限 " + capTokens + " tokens";
        } else {
            return;
        }
        log.warn("[QuotaShortCircuit] 本次请求{}，调用前拦截: requestId={}", reason, requestId);
        // 被门拦下的调用不一定让整轮失败（图里已有部分产物时轮次仍会“成功”收尾）——
        // 给追溯打上降级原因，看板上能看到这一轮没按设计跑完（2026-12-15 实弹：拦了 2 次、轨迹却是 SUCCESS）
        if (com.agentic.framework.trace.core.TraceContext.active()
                && com.agentic.framework.trace.core.TraceContext.current().degradedReason == null) {
            com.agentic.framework.trace.core.TraceContext.current().degradedReason = "turn_limit";
        }
        throw ModelQuotaExceptionSupport.turnLimitExceeded(reason);
    }

    private static Long positiveNumberOf(Object value) {
        return value instanceof Number number && number.longValue() > 0 ? number.longValue() : null;
    }

    /**
     * 短路作用域：优先轮次 clientMessageId（图流重试/跨 requestId 复用同一轮次
     * 仍可命中；CV-A4（A4b）改从令牌实例取），缺失时回退请求 requestId（非聊天链路/测试）。
     */
    private static String scopeOf(ModelRequest request) {
        if (request == null || request.getContext() == null) {
            return null;
        }
        Object inst = request.getContext().get(TokenUsageInterceptor.cancellationInstanceKey());
        if (inst instanceof com.agentic.framework.stream.cancellation.TurnCancellation tc
                && tc.clientMessageId() != null && !tc.clientMessageId().isBlank()) {
            return tc.clientMessageId();
        }
        Object rid = request.getContext().get(TokenUsageInterceptor.requestIdKey());
        return rid instanceof String s && !s.isBlank() ? s : null;
    }
}
