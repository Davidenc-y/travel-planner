package com.travel.domain.agent.budget;

import com.travel.domain.agent.AbstractReactSubAgent;
import com.agentic.framework.workflow.core.WorkflowNode;
import com.agentic.framework.workflow.supervisor.TokenUsageInterceptor;
import com.agentic.framework.workflow.supervisor.ModelRouteInterceptor;
import com.travel.domain.agent.QuotaShortCircuitInterceptor;
import com.travel.memory.prompt.PromptTemplates;
import lombok.extern.slf4j.Slf4j;
import com.alibaba.cloud.ai.graph.agent.ReactAgent;
import com.alibaba.cloud.ai.graph.agent.interceptor.ModelInterceptor;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * 预算估算 Agent（M3-7：基于 AbstractReactSubAgent 模板，行为与原实现一致）。
 */
@Slf4j
@Component
public class BudgetEstimationAgent extends AbstractReactSubAgent implements WorkflowNode {

    private final ChatModel lightModel;
    private final TokenUsageInterceptor tokenUsageInterceptor;
    private final ModelRouteInterceptor modelRouteInterceptor;
    private final QuotaShortCircuitInterceptor quotaShortCircuitInterceptor;
    private final PromptTemplates promptTemplates;

    public BudgetEstimationAgent(@Qualifier("lightModel") ChatModel lightModel,
                                 TokenUsageInterceptor tokenUsageInterceptor,
                                 ModelRouteInterceptor modelRouteInterceptor,
                                 QuotaShortCircuitInterceptor quotaShortCircuitInterceptor,
                                 PromptTemplates promptTemplates) {
        this.lightModel = lightModel;
        this.tokenUsageInterceptor = tokenUsageInterceptor;
        this.modelRouteInterceptor = modelRouteInterceptor;
        this.quotaShortCircuitInterceptor = quotaShortCircuitInterceptor;
        this.promptTemplates = promptTemplates;
    }

    @Override
    protected ChatModel model() {
        // BU-2（R21 装饰器）：限流 429 状态级退避重试 2 次（2s/5s）；额度/其他异常零重试原样抛
        return new com.travel.domain.agent.RateLimitRetryChatModel(lightModel);
    }

    /** BF-7b：可见性放宽 protected→public（WorkflowNode SPI 契约，机械披露）。 */
    @Override
    public String name() {
        return "budget_estimation";
    }

    /** BF-7b（E-67）：WorkflowNode SPI——节点承载的可执行 ReAct 代理。 */
    @Override
    public ReactAgent agent() {
        return getAgent();
    }

    @Override
    protected String description() {
        return "估算旅游行程总费用";
    }

    @Override
    protected String systemPrompt() {
        return promptTemplates.agentBudgetSystem();
    }

    @Override
    protected String instruction() {
        return promptTemplates.agentBudgetInstruction();
    }

    @Override
    protected String outputKey() {
        return "budgetEstimate";
    }

    @Override
    protected TokenUsageInterceptor interceptor() {
        return tokenUsageInterceptor;
    }

    @Override
    protected ModelRouteInterceptor modelRouteInterceptor() {
        return modelRouteInterceptor;
    }

    @Override
    protected QuotaShortCircuitInterceptor quotaShortCircuitInterceptor() {
        return quotaShortCircuitInterceptor;
    }

    /** BU-2b：限流重试尽→确定性降级估算（结构化 JSON，图继续轮次完整完成）。 */
    @Override
    protected ModelInterceptor degradeInterceptor() {
        return new com.travel.domain.agent.RateLimitDegradeInterceptor(
                com.travel.domain.agent.RateLimitDegradeInterceptor.DegradeMode.BUDGET);
    }
}
