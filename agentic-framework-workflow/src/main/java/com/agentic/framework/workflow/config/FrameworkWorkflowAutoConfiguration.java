package com.agentic.framework.workflow.config;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 框架工作流装配（BE-9b 壳，BF-9 实质化，BG-4a 条件化；E-68/E-70）。
 *
 * <p>Properties 通道：{@code 迁移期旧键族} 旧键经桥接投影（BO-2b legacy 类已删）+
 * // CH-C2①：ChatCancellationPubSubProperties（agentic.chat.cancellation.*）键绑定注册迁
 * framework-stream 模块 FrameworkStreamAutoConfiguration（CG-D1 合流后类居所=同模块注册）。
 * 注册迁至本类 @EnableConfigurationProperties（原 @Component 走三扫描锚退役）。
 * 零 @Bean 维持：拦截器族（TokenUsage/ModelRoute/QuotaShortCircuit）需 ChatModel/网关上下文，
 * WorkflowNode SPI 实现滞留业务侧（BF-7b 四节点）——在无模型上下文的应用强注册=启动风险，
 * 移动件经宿主扫描锚原样。</p>
 *
 * <p>类级条件由复合注解 {@link ConditionalOnAgenticWorkflow} 统一承载（E-73）：类路径
 * StringRedisTemplate + {@code agentic.workflow.enabled}（原 agentic.framework.workflow 键自
 * BF-9 引入以来全仓零引用，键面随 E-71 前缀方案统一为 agentic.workflow，matchIfMissing
 * 语义不变）。</p>
 */
@AutoConfiguration
@ConditionalOnAgenticWorkflow
@EnableConfigurationProperties(AgenticWorkflowProperties.class)  // CI-D7：AgenticTraceProperties 注册迁回 TraceAutoConfiguration（重复注册退役；bean 供给不变）
public class FrameworkWorkflowAutoConfiguration {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(FrameworkWorkflowAutoConfiguration.class);

    /** BM-3（R17）：Supervisor 渲染中性接口缺省 no-op（业务侧 chat-domain 桥接 bean 声明后让位；
     *  框架单测/无业务宿主环境 toText=空串/textLen=0，路径段不误标——R5 披露）。 */
    @Bean
    @ConditionalOnMissingBean(com.agentic.framework.workflow.supervisor.SupervisorResponseRenderer.class)
    public com.agentic.framework.workflow.supervisor.SupervisorResponseRenderer supervisorResponseRenderer() {
        // CV-H2⑧：兜底 no-op 被使用时 WARN（提示宿主未提供业务渲染实现=路径段标记退化面）
        log.warn("[SupervisorRenderer] 兜底 no-op 渲染器装配生效——宿主未提供 SupervisorResponseRenderer 业务实现（路径段标记退化=toText 空串）");
        return new com.agentic.framework.workflow.supervisor.SupervisorResponseRenderer() {
            @Override public String toText(Object value) { return ""; }
            @Override public int textLen(String text) { return 0; }
        };
    }

    /** BK-6c：取消观测 SPI 缺省 no-op（业务侧桥接 bean 声明后让位）。 */
    @Bean
    @ConditionalOnMissingBean
    public com.agentic.framework.stream.cancellation.CancellationObservabilityPort cancellationListenerObserver() {
        return new com.agentic.framework.stream.cancellation.CancellationObservabilityPort() {
            @Override public void register(String group, String name, String enabledKey, Runnable start, Runnable stop) { }
            @Override public void recordConsumed(String consumerKey) { }
            @Override public void recordRejected(String consumerKey) { }
        };
    }


    /**
     * 健康探针嵌套装配：仅当 actuator 在类路径时注册；追踪配置状态面零依赖
     * （BG-4b，追踪执行体走宿主扫描锚——论证见 AgenticWorkflowHealthIndicator）。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.boot.actuate.health.HealthIndicator")
    static class WorkflowHealthConfiguration {

        @Bean
        @ConditionalOnMissingBean
        @ConditionalOnClass(name = "org.springframework.boot.actuate.health.HealthIndicator")
        public AgenticWorkflowHealthIndicator agenticWorkflowHealthIndicator(AgenticWorkflowProperties properties) {
            return new AgenticWorkflowHealthIndicator(properties);
        }
    }
}
