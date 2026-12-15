package com.travel.domain.agent.executors;
import com.travel.domain.agent.executors.SupervisorGraphExecutor;
import com.travel.domain.agent.executors.SupervisorStreamExecutor;
import com.travel.domain.agent.executors.DirectAnswerExecutor;
import com.travel.domain.agent.executors.StreamRouteSupport;
import com.travel.domain.agent.render.SupervisorResponseFormatter;
import com.travel.domain.agent.render.TravelSupervisorResponseRenderer;
import com.travel.domain.agent.render.SupervisorResponseSupport;
import com.travel.domain.agent.render.SectionLabels;
import com.travel.domain.agent.guard.QuotaShortCircuitInterceptor;
import com.travel.domain.agent.guard.RateLimitDegradeInterceptor;
import com.travel.domain.agent.guard.CircuitExemptions;
import com.travel.domain.agent.support.PlanningHeuristics;
import com.travel.domain.agent.support.DestinationContext;
import com.travel.domain.agent.support.DoneKeys;
import com.agentic.framework.core.content.UserFence;
import com.travel.domain.agent.support.DegradeMarkers;
import com.travel.domain.agent.TravelSupervisorAgent;
import com.travel.domain.agent.AbstractReactSubAgent;

import com.agentic.framework.workflow.supervisor.TokenUsageInterceptor;
import com.travel.common.exception.BusinessException;
import com.agentic.framework.trace.core.TraceContext;
import com.agentic.framework.stream.cancellation.TurnCancellation;

/**
 * Z-4d：Supervisor 双执行器模板基类（预算七件单点化）。
 *
 * <p>W-2b 在 Graph/Stream 两侧维护的对称段（token 台账字段 / 轮预算上限 / 重试准入裁决 /
 * scopeKey 推导）单点化至此——真实体自 {@link SupervisorGraphExecutor} 逐字搬运，
 * 与 {@link SupervisorStreamExecutor} 同名方法逐字节对账一致（仅 javadoc 措辞微差，
 * 见 Z-4d 对位表）。子类经继承接管七件（2/2 换基接线），W/X 批等价单测双份跑基类。</p>
 *
 * <p>可见性说明：turnBudgetCap 原两侧均为 private，基类放宽为包级（同包测试直连面，
 * 语义零变化）；turnTokenSpend/enforceRetryTurnBudget 保持既有包级可见。</p>
 */
public abstract class AbstractSupervisorExecutor {

    protected final TokenUsageInterceptor tokenUsageInterceptor;

    /** BM-3（R17/R5）：追溯工具经构造注入（内持 SupervisorResponseRenderer 中性接口） */
    protected final com.agentic.framework.workflow.supervisor.SupervisorTraceSupport traceSupport;

    protected AbstractSupervisorExecutor(TokenUsageInterceptor tokenUsageInterceptor,
                                         com.agentic.framework.workflow.supervisor.SupervisorTraceSupport traceSupport) {
        this.tokenUsageInterceptor = tokenUsageInterceptor;
        this.traceSupport = traceSupport;
    }

    /** S-C2b：意图分级预算（缺省自给=未接线时等价内置档；Graph/Stream 同款模式，Z-4d 单点化） */
    public com.travel.domain.config.ChatBudgetPresets budgetPresets = new com.travel.domain.config.ChatBudgetPresets();

    /**
     * S-C2b：意图分级预算注入（W-AR-1 修型：两侧 setter 逐字同构，Z-4d 单点化）。
     */
    /** 意图分级预算注入（W-AR-1 修型：两侧 setter 逐字同构，Z-4d 单点化）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setBudgetPresets(com.travel.domain.config.ChatBudgetPresets budgetPresets) {
        this.budgetPresets = budgetPresets;
    }

    /** 出行风格不臆测守卫的词表（未装配=守卫关闭，直构测试零行为）。 */
    private com.travel.common.config.ChatWordLists wordLists;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setWordLists(com.travel.common.config.ChatWordLists wordLists) {
        this.wordLists = wordLists;
    }

    /**
     * 图跑完后、渲染与落库前：偏好产物里的 travelStyle 若既不在用户画像里、用户也没说过，就置空
     * （{@link com.travel.domain.agent.preference.TravelStyleGuard}）。只改 state 里的 preference 键。
     */
    void guardPreferenceStyle(com.alibaba.cloud.ai.graph.OverAllState state, String composedInput) {
        if (state == null || wordLists == null) {
            return;
        }
        Object raw = state.value("preference").orElse(null);
        if (!(raw instanceof String text) || text.isBlank()) {
            return;
        }
        String guarded = com.travel.domain.agent.preference.TravelStyleGuard.stripFabricatedStyle(text, composedInput, wordLists);
        if (!guarded.equals(text)) {
            state.updateState(java.util.Map.of("preference", guarded));
        }
    }

    /** W-2b：重试轮跨轮 token 台账（key=scopeKey=clientMessageId 回退 requestId；E-48 规范 ConcurrentMap，轮 finally 清键；包级可见=单测直连） */
    public final java.util.concurrent.ConcurrentHashMap<String, Long> turnTokenSpend = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * W-2b：轮总预算上限——与预算门（{@link #armPerRequestCaps} 写入处）同源。
     * CY 事故修复（2026-12-15）：意图未分类同样按 PLANNING 标准档给上限——此前意图为空直接返回 null，
     * 而生产流式分支不设 budgetIntent，重试准入守卫从未在主路径上生效；预算档未绑定返回 null=守卫跳过零行为。
     */
    public Long turnBudgetCap() {
        return budgetPresets.resolveIfBound(
                        TraceContext.active() ? TraceContext.current().budgetIntent : null)
                .map(preset -> (long) preset.getMaxTokens())
                .orElse(null);
    }

    /** W-2b：重试准入裁决（包级可见=单测直连）——turnKey 已耗 + 在途累计 &gt; cap 抛 40314（单次请求用量上限）；预算档未绑定零行为。 */
    public void enforceRetryTurnBudget(String spendKey, String requestId) {
        Long cap = turnBudgetCap();
        if (cap == null) {
            return;
        }
        long projected = turnTokenSpend.getOrDefault(spendKey, 0L)
                + tokenUsageInterceptor.peek(requestId)[2];
        if (projected > cap) {
            throw com.travel.domain.service.support.ModelQuotaExceptionSupport.turnLimitExceeded(
                    "重试后累计用量将超过上限 " + cap + " tokens");
        }
    }

    /** 本次轮的预算档：意图未分类按 PLANNING 标准档；预算档未绑定（直构/测试）=empty。 */
    protected java.util.Optional<com.travel.domain.config.ChatBudgetPresets.BudgetPreset> turnPreset() {
        return budgetPresets.resolveIfBound(
                TraceContext.active() ? TraceContext.current().budgetIntent : null);
    }

    /**
     * 给一次图执行的配置装上单次请求用量门：token 门 + 模型调用次数门（拦截器经 metadata 跨线程读取，E-48 合规）。
     * 首轮与整图重试轮同点调用——重试轮是新 requestId、计数从零起，所以另有 {@link #enforceRetryTurnBudget} 做跨轮准入。
     */
    public void armPerRequestCaps(com.alibaba.cloud.ai.graph.RunnableConfig.Builder builder) {
        turnPreset().ifPresent(preset -> builder
                .addMetadata(TokenUsageInterceptor.budgetMaxTokensKey(), preset.getMaxTokens())
                .addMetadata(TokenUsageInterceptor.budgetMaxCallsKey(),
                        TokenUsageInterceptor.modelCallsCapForSteps(preset.getMaxSteps())));
    }

    /**
     * 本次图执行是否撞上单次请求用量门：是则返回带原因的业务异常（40314），否则 null。
     * 入参取拦截器计数（token 用 peek、次数用 peekCalls），须在 endAndGet 之前取。
     */
    public BusinessException perRequestCapExceeded(long usedTokens, long calls) {
        return turnPreset().map(preset -> {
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

    /** W-2b/M6-42：scopeKey 推导（clientMessageId 非空优先，回退 requestId；两侧原内联推导逐字同构，Z-4d 单点化）。 */
    public static String scopeKeyOf(TurnCancellation cancel, String requestId) {
        return cancel.clientMessageId() != null && !cancel.clientMessageId().isBlank()
                ? cancel.clientMessageId() : requestId;
    }
}
