package com.agentic.framework.trace.config;

import com.agentic.framework.trace.core.AgentTraceCollector;
import com.agentic.framework.trace.store.LogTraceStore;
import com.agentic.framework.trace.core.ModelRouteTracker;
import com.agentic.framework.trace.core.TraceGateway;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * 链路追踪装配化总开关（BI-5 壳，E-73 形态对齐 AiGatewayAutoConfiguration）。
 *
 * <p>既有装配原样保留：追踪执行体（TraceGateway/AgentTraceCollector/Mysql/LogTraceStore/
 * ModelRouteTracker/TtftChannel）经 AutoConfiguration.imports 自动装配承载（宿主扫描锚
 * 历史=BE-9b 已退役）；BL-2b 起
 * 框架内读取单源=AgenticTraceProperties（{@code agentic.trace.*}，镜像字段）；
 * BO-2a（E-103①②）：末位业务消费方 TraceAspect 已迁 AgenticTraceProperties，
 * legacy TraceProperties 注册撤除（BL-audit1 判例反转面——当时注册在位是因业务注入
 * legacy 型，现业务零注入）；旧键经 NamespaceBridge
 * 投影续命。<b>BS-7 实锚定版</b>：BO-2b 删除对象=legacy TraceProperties 类（已删），
 * 本类为活装配家（TraceGateway/AgentTraceCollector 活 @Bean 面）非删除对象。
 * 本类叠加 {@code agentic.trace.enabled}
 * 总开关声明面（缺省 true=现状等价），为 BI-6 TraceStore SPI 收集点提供主闸门。</p>
 */
@AutoConfiguration
@Slf4j
// CV-H2⑤：自指 @ConditionalOnClass(TraceGateway) 删除（同类恒真面退役）
@ConditionalOnProperty(prefix = "agentic.trace", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(AgenticTraceProperties.class) // BO-2a: legacy TraceProperties 注册撤除（业务消费方零注入双核验后，E-103② 注册点单化）
public class TraceAutoConfiguration {

    /** BJ-8a：@ConditionalOnMissingBean 全覆盖（E-73 三注解补全）；条件语义自原 @Component 原样迁入。 */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "agentic.trace", name = "enabled", havingValue = "true", matchIfMissing = true)
    public TraceGateway traceGateway(AgentTraceCollector collector, ModelRouteTracker modelRouteTracker) {
        return new TraceGateway(collector, modelRouteTracker);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "agentic.trace", name = "enabled", havingValue = "true", matchIfMissing = true)
    public AgentTraceCollector agentTraceCollector(com.agentic.framework.trace.spi.TraceStore traceStore,
                                                   AgenticTraceProperties properties,
                                                   ModelRouteTracker modelRouteTracker) {
        return new AgentTraceCollector(traceStore, properties, modelRouteTracker);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "agentic.trace", name = "enabled", havingValue = "true", matchIfMissing = true)
    public ModelRouteTracker modelRouteTracker() {
        return new ModelRouteTracker();
    }

    /** BW-8①：自举兜底——业务 MysqlTraceStore（store=mysql 先注册）让位；缺业务实现时降级日志存储
     *  （store=mysql 但业务实现缺席的场景经方法体内 warn 一行披露）。声明保持类内末位。 */
    @Bean
    @ConditionalOnMissingBean(com.agentic.framework.trace.spi.TraceStore.class)
    public LogTraceStore logTraceStore() {
        log.warn("[Trace] TraceStore 未由业务提供，降级 LogTraceStore 自举（BW-8①）");
        return new LogTraceStore();
    }
    /** CJ-C5：Trace 健康指示器装配（actuator optional 缺席=零装配；纯观测类型上报面）。 */
    @org.springframework.boot.autoconfigure.condition.ConditionalOnClass(
            name = "org.springframework.boot.actuate.health.HealthIndicator")
    static class TraceHealthConfig {
        @org.springframework.context.annotation.Bean
        @org.springframework.boot.autoconfigure.condition.ConditionalOnClass(
                name = "org.springframework.boot.actuate.health.HealthIndicator")
        @org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean // CV-H2⑤：健康 bean 宿主覆写面
        public com.agentic.framework.trace.health.AgenticTraceHealthIndicator agenticTraceHealthIndicator(
                org.springframework.beans.factory.ObjectProvider<AgenticTraceProperties> propsProvider) {
            return new com.agentic.framework.trace.health.AgenticTraceHealthIndicator(propsProvider);
        }
    }
}
