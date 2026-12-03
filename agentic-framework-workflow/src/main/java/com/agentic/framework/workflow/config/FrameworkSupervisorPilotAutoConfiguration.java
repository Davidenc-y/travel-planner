package com.agentic.framework.workflow.config;

import com.agentic.framework.workflow.supervisor.ActionFingerprinter;
import com.agentic.framework.workflow.supervisor.ModelRouteInterceptor;
import com.agentic.framework.workflow.supervisor.QuotaTripwire;
import com.agentic.framework.workflow.supervisor.SpanModelInterceptor;
import com.agentic.framework.workflow.supervisor.SupervisorTraceSupport;
import com.agentic.framework.workflow.supervisor.TokenUsageInterceptor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * CL-D3：workflow 试点 3 类装配迁移（@Component→@Bean；独立 AutoConfig=既有
 * FrameworkWorkflowAutoConfiguration"拦截器族（ChatModel 链三族）滞留宿主扫描"
 * 约束语义不碰——本 3 类为 trace/配额面框架内自足依赖（TraceGateway 构造注入），
 * 与 ChatModel 拦截器族非同族，javadoc 判例区分在案）。bean 面（名/类型）由
 * PilotComponentSnapshotTest 快照逐字节比对锁定。
 *
 * <p>CM-E8：第二批 3 类（TokenUsageInterceptor/SupervisorTraceSupport/SpanModelInterceptor）
 * 同面迁移——@Component 删除+三 @Bean（@ConditionalOnMissingBean backstop）；bean 名
 * （tokenUsageInterceptor/supervisorTraceSupport/spanModelInterceptor）与 singleton 作用域
 * 与组件扫描面逐字节等价，由 WorkflowTraceComponentSnapshotTest 锁定。依赖经方法参数注入：
 * TurnCancellationRegistry（FrameworkCancellationAutoConfiguration 供给）/Environment/
 * ObjectProvider&lt;QuotaTripwire&gt;（本类 quotaTripwire）/SupervisorResponseRenderer（本类
 * FrameworkWorkflowAutoConfiguration no-op backstop）/SpanSink（trace SPI；宿主桥接 bean
 * 供给=chat-domain SpanSinkBridgeConfiguration，knowledge 进程由 AgentTraceCollector 承载）。</p> */
@AutoConfiguration
@AutoConfigureAfter(name = {
        "com.agentic.framework.trace.config.TraceAutoConfiguration",
        "com.agentic.framework.stream.config.FrameworkCancellationAutoConfiguration",
        "com.agentic.framework.workflow.config.FrameworkWorkflowAutoConfiguration"
})
@ConditionalOnAgenticWorkflow
public class FrameworkSupervisorPilotAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public ModelRouteInterceptor modelRouteInterceptor(
            com.agentic.framework.trace.core.TraceGateway traceGateway) {
        return new ModelRouteInterceptor(traceGateway);
    }

    @Bean
    @ConditionalOnMissingBean
    public ActionFingerprinter actionFingerprinter() {
        return new ActionFingerprinter();
    }

    @Bean
    @ConditionalOnMissingBean
    public QuotaTripwire quotaTripwire() {
        return new QuotaTripwire();
    }

    /** CM-E8：TokenUsageInterceptor（组件扫描面→@Bean；bean 名/singleton 作用域等价）。 */
    @Bean
    @ConditionalOnMissingBean
    public TokenUsageInterceptor tokenUsageInterceptor(
            com.agentic.framework.stream.cancellation.registry.TurnCancellationRegistry cancellationRegistry,
            org.springframework.core.env.Environment environment,
            org.springframework.beans.factory.ObjectProvider<QuotaTripwire> quotaTripwireProvider) {
        return new TokenUsageInterceptor(cancellationRegistry, environment, quotaTripwireProvider);
    }

    /** CM-E8：SupervisorTraceSupport（渲染器经 FrameworkWorkflowAutoConfiguration no-op backstop）。 */
    @Bean
    @ConditionalOnMissingBean
    public SupervisorTraceSupport supervisorTraceSupport(
            com.agentic.framework.workflow.supervisor.SupervisorResponseRenderer renderer) {
        return new SupervisorTraceSupport(renderer);
    }

    /** CM-E8：SpanModelInterceptor（SpanSink=trace SPI，宿主桥接承载）。 */
    @Bean
    @ConditionalOnMissingBean
    public SpanModelInterceptor spanModelInterceptor(
            com.agentic.framework.trace.spi.SpanSink spanSink) {
        return new SpanModelInterceptor(spanSink);
    }
}
