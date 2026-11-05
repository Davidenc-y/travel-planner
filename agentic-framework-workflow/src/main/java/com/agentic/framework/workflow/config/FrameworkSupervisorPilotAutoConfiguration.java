package com.agentic.framework.workflow.config;

import com.agentic.framework.workflow.supervisor.ActionFingerprinter;
import com.agentic.framework.workflow.supervisor.ModelRouteInterceptor;
import com.agentic.framework.workflow.supervisor.QuotaTripwire;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * CL-D3：workflow 试点 3 类装配迁移（@Component→@Bean；独立 AutoConfig=既有
 * FrameworkWorkflowAutoConfiguration"拦截器族（ChatModel 链三族）滞留宿主扫描"
 * 约束语义不碰——本 3 类为 trace/配额面框架内自足依赖（TraceGateway 构造注入），
 * 与 ChatModel 拦截器族非同族，javadoc 判例区分在案）。bean 面（名/类型）由
 * PilotComponentSnapshotTest 快照逐字节比对锁定。
 */
@AutoConfiguration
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
}
