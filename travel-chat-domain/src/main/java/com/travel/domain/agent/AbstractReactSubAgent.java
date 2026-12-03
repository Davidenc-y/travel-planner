package com.travel.domain.agent;
import com.travel.domain.agent.executors.SupervisorGraphExecutor;
import com.travel.domain.agent.executors.SupervisorStreamExecutor;
import com.travel.domain.agent.executors.AbstractSupervisorExecutor;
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

import org.springframework.beans.factory.ObjectProvider;
import com.agentic.framework.workflow.supervisor.DedupSubAgentHook;
import com.alibaba.cloud.ai.graph.agent.ReactAgent;
import com.alibaba.cloud.ai.graph.agent.interceptor.ModelInterceptor;
import com.agentic.framework.workflow.supervisor.SpanModelInterceptor;
import com.agentic.framework.workflow.supervisor.ModelRouteInterceptor;
import com.travel.domain.agent.guard.QuotaShortCircuitInterceptor;
import com.agentic.framework.workflow.supervisor.TokenUsageInterceptor;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;

import java.util.ArrayList;
import java.util.List;

/**
 * M3-7：React 子 Agent 模板（消除 4 个子 Agent 的 init/getAgent 样板重复）。
 * 子类只需提供 name/model/description/systemPrompt/instruction/outputKey/tools/interceptor。
 */
@Slf4j
public abstract class AbstractReactSubAgent {

    /** M13-3：派发去重开关（false=现状，不加 Hook） */
    @Value("${travel.chat.supervisor.dispatch-dedup.enabled:false}")
    private boolean dispatchDedupEnabled;

    private ReactAgent agent;

    @PostConstruct
    public final void init() {
        try {
            var builder = ReactAgent.builder()
                    .name(name())
                    .model(model())
                    .description(description())
                    .systemPrompt(systemPrompt() + "\n" + com.agentic.framework.core.content.UserFence.systemNote())
                    .instruction(instruction())
                    .outputKey(outputKey());
            List<ToolCallback> tools = tools();
            if (tools != null && !tools.isEmpty()) {
                builder.tools(tools);
            }
            if (dispatchDedupEnabled) {
                builder.hooks(new com.agentic.framework.workflow.supervisor.DedupSubAgentHook(outputKey()));
            }
            ModelInterceptor tokenInterceptor = interceptor();
            ModelInterceptor routeInterceptor = modelRouteInterceptor();
            QuotaShortCircuitInterceptor quotaInterceptor = quotaShortCircuitInterceptor();
            // M8-9m：quota 必须处于链最外层（最后加入）——先检查短路再发起模型调用，
            // 且能捕获同步异常/流式 onError 后置位，短路后续并发节点
            List<ModelInterceptor> interceptors = new ArrayList<>(3);
            if (tokenInterceptor != null) {
                interceptors.add(tokenInterceptor);
            }
            if (routeInterceptor != null) {
                interceptors.add(routeInterceptor);
            }
            if (quotaInterceptor != null) {
                interceptors.add(quotaInterceptor);
            }
            // BU-2b：限流降级拦截器（子类注入；最后加入=链最外层——quota 语义保持内层）
            ModelInterceptor degradeInterceptor = degradeInterceptor();
            if (degradeInterceptor != null) {
                interceptors.add(degradeInterceptor);
            }
            // S-B6b：Span 拦截器挂最内层（index 0=最贴 handler）——量纯模型调用耗时；
            // requestId 经 ModelRequest context 显式传递（跨线程合规，见 SpanModelInterceptor）
            SpanModelInterceptor spanInterceptor = spanModelInterceptorProvider == null
                    ? null : spanModelInterceptorProvider.getIfAvailable();
            if (spanInterceptor != null) {
                interceptors.add(0, spanInterceptor);
            }
            if (!interceptors.isEmpty()) {
                builder.interceptors(interceptors.toArray(new ModelInterceptor[0]));
            }
            this.agent = builder.build();
            log.info("{} 初始化完成", getClass().getSimpleName());
        } catch (Exception e) {
            log.error("{} 初始化失败", getClass().getSimpleName(), e);
            throw new RuntimeException("Failed to build " + getClass().getSimpleName()
                    + ": " + e.getMessage(), e);
        }
    }

    /** 供 StateGraph 节点调用 */
    public ReactAgent getAgent() {
        return agent;
    }

    /** BZ-1：outputKey 公共访问面（并行预执行单元构建；原 protected 仅子类可见）。 */
    public String declaredOutputKey() {
        return outputKey();
    }

    protected abstract ChatModel model();

    protected abstract String name();

    protected abstract String description();

    protected abstract String systemPrompt();

    protected abstract String instruction();

    protected abstract String outputKey();

    protected List<ToolCallback> tools() {
        return List.of();
    }

    protected TokenUsageInterceptor interceptor() {
        return null;
    }

    /** M7：图流模型路由拦截器（子类注入共享 Bean；null=不挂载）。 */
    protected ModelRouteInterceptor modelRouteInterceptor() {
        return null;
    }

    /** M8-9m：额度不足短路拦截器（子类注入共享 Bean；null=不挂载）。 */
    protected QuotaShortCircuitInterceptor quotaShortCircuitInterceptor() {
        return null;
    }

    /** BU-2b：限流降级拦截器（子类注入新实例；null=不挂载；链最外层——quota 之后）。 */
    protected ModelInterceptor degradeInterceptor() {
        return null;
    }

    /** S-B6b：图流子代理 Span 拦截器。CK-E2：Provider 型收敛（bean 缺省/直构未注值=getIfAvailable()
     *  返回 null=不挂载）。抽象基类无统一构造面（子类构造各异），保持字段注入形态=诚实披露，
     *  optional null 语义已由 Provider 承载（E2 目标=显式化 optional，非教条构造化）。 */
    @Autowired(required = false)
    private ObjectProvider<SpanModelInterceptor> spanModelInterceptorProvider;
}
