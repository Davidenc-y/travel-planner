package com.travel.domain.agent.preference;

import com.travel.domain.agent.AbstractReactSubAgent;
import com.travel.domain.config.AgentModelResolver;
import com.agentic.framework.workflow.core.WorkflowNode;
import com.agentic.framework.workflow.supervisor.TokenUsageInterceptor;
import com.agentic.framework.workflow.supervisor.ModelRouteInterceptor;
import com.travel.domain.agent.guard.QuotaShortCircuitInterceptor;
import com.travel.domain.memory.longterm.ProfileToolProvider;
import com.travel.memory.prompt.PromptTemplates;
import lombok.extern.slf4j.Slf4j;
import com.alibaba.cloud.ai.graph.agent.ReactAgent;
import com.alibaba.cloud.ai.graph.agent.interceptor.ModelInterceptor;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 偏好分析 Agent（M3-7：基于 AbstractReactSubAgent 模板，行为与 F64/F27 原实现一致）。
 */
@Slf4j
@Component
public class PreferenceAnalysisAgent extends AbstractReactSubAgent implements WorkflowNode {

    private final AgentModelResolver modelResolver;
    private final TokenUsageInterceptor tokenUsageInterceptor;
    private final ModelRouteInterceptor modelRouteInterceptor;
    private final QuotaShortCircuitInterceptor quotaShortCircuitInterceptor;
    private final ProfileToolProvider profileToolProvider;
    private final PromptTemplates promptTemplates;

    /** CY-A3（审计修订 CY-AUDIT-2）：运行时兴趣词表（setter 注入，构造器签名不变；null=原样模板）。 */
    private com.travel.common.config.ChatWordLists wordLists;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setWordLists(com.travel.common.config.ChatWordLists wordLists) {
        this.wordLists = wordLists;
    }

    public PreferenceAnalysisAgent(AgentModelResolver modelResolver,
                                   TokenUsageInterceptor tokenUsageInterceptor,
                                   ModelRouteInterceptor modelRouteInterceptor,
                                   QuotaShortCircuitInterceptor quotaShortCircuitInterceptor,
                                   ProfileToolProvider profileToolProvider,
                                   PromptTemplates promptTemplates) {
        this.modelResolver = modelResolver;
        this.tokenUsageInterceptor = tokenUsageInterceptor;
        this.modelRouteInterceptor = modelRouteInterceptor;
        this.quotaShortCircuitInterceptor = quotaShortCircuitInterceptor;
        this.profileToolProvider = profileToolProvider;
        this.promptTemplates = promptTemplates;
    }

    @Override
    protected org.springframework.ai.chat.model.ChatModel model() {
        return modelResolver.decorated(name());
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
        String tpl = promptTemplates.agentPreferenceInstruction();
        if (wordLists == null || wordLists.getInterestWords() == null || wordLists.getInterestWords().isEmpty()) {
            return tpl;   // 未注入（非 Spring 直构）：原样返回模板
        }
        return tpl.formatted(String.join("/", wordLists.getInterestWords()));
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

    /** BU-2b：限流重试尽→空结构降级（下游空偏好容忍，BK 先例；图继续轮次完整完成）。 */
    @Override
    protected ModelInterceptor degradeInterceptor() {
        return modelResolver.degradeInterceptor(name());
    }
}
