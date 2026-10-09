package com.travel.planning.agent.preference;

import com.travel.planning.agent.AbstractReactSubAgent;
import com.agentic.framework.workflow.WorkflowNode;
import com.agentic.framework.workflow.supervisor.TokenUsageInterceptor;
import com.agentic.framework.workflow.supervisor.ModelRouteInterceptor;
import com.travel.planning.agent.supervisor.QuotaShortCircuitInterceptor;
import com.travel.planning.memory.longterm.ProfileToolProvider;
import com.travel.memory.prompt.PromptTemplates;
import lombok.extern.slf4j.Slf4j;
import com.alibaba.cloud.ai.graph.agent.ReactAgent;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 偏好分析 Agent（M3-7：基于 AbstractReactSubAgent 模板，行为与 F64/F27 原实现一致）。
 */
@Slf4j
@Component
public class PreferenceAnalysisAgent extends AbstractReactSubAgent implements WorkflowNode {

    private final ChatModel lightModel;
    private final TokenUsageInterceptor tokenUsageInterceptor;
    private final ModelRouteInterceptor modelRouteInterceptor;
    private final QuotaShortCircuitInterceptor quotaShortCircuitInterceptor;
    private final ProfileToolProvider profileToolProvider;
    private final PromptTemplates promptTemplates;

    public PreferenceAnalysisAgent(@Qualifier("lightModel") ChatModel lightModel,
                                   TokenUsageInterceptor tokenUsageInterceptor,
                                   ModelRouteInterceptor modelRouteInterceptor,
                                   QuotaShortCircuitInterceptor quotaShortCircuitInterceptor,
                                   ProfileToolProvider profileToolProvider,
                                   PromptTemplates promptTemplates) {
        this.lightModel = lightModel;
        this.tokenUsageInterceptor = tokenUsageInterceptor;
        this.modelRouteInterceptor = modelRouteInterceptor;
        this.quotaShortCircuitInterceptor = quotaShortCircuitInterceptor;
        this.profileToolProvider = profileToolProvider;
        this.promptTemplates = promptTemplates;
    }

    @Override
    protected ChatModel model() {
        return lightModel;
    }

    /** BF-7b：可见性放宽 protected→public（WorkflowNode SPI 契约，机械披露）。 */
    @Override
    public String name() {
        return "preference_analysis";
    }

    /** BF-7b（E-67）：WorkflowNode SPI——节点承载的可执行 ReAct 代理。 */
    @Override
    public ReactAgent agent() {
        return getAgent();
    }

    @Override
    protected String description() {
        return "从用户输入中提取目的地、天数、预算、兴趣等结构化偏好数据";
    }

    @Override
    protected String systemPrompt() {
        return promptTemplates.agentPreferenceSystem();
    }

    @Override
    protected String instruction() {
        return promptTemplates.agentPreferenceInstruction();
    }

    @Override
    protected String outputKey() {
        return "preference";
    }

    @Override
    protected List<ToolCallback> tools() {
        return profileToolProvider.toolCallbacks();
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
}
