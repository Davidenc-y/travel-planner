package com.agentic.framework.stream.config;

import com.agentic.framework.stream.config.AgenticStreamHealthIndicator;
import com.agentic.framework.stream.config.AgenticStreamProperties;
import com.agentic.framework.stream.config.ConditionalOnAgenticStream;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * BE-5b：框架流式装配壳（方案附录 A 同构；E-63 防双注册）。
 *
 * <p>零 service @Bean（BE-5b 已审计约束，BG-2 维持）：@Component bean（SseStreamAdapter/
 * StreamPayloadMapper/ChatStreamProperties/service 子包）经 PlanningApplication 的 ChatStreamMarker
 * 扫描锚与 KnowledgeApplication 显式类名单选择性装配（knowledge 禁 service 子包——硬约束），
 * AutoConfiguration 注册 service Bean 会在 knowledge 上下文强注 chat-domain 依赖 bean=启动失败。</p>
 *
 * <p>类级条件由复合注解 {@link ConditionalOnAgenticStream} 统一承载（E-73）：类路径 SseEmitter +
 * {@code agentic.stream.enabled}（原 agentic.framework.stream 键自 BF-9 引入以来全仓零引用，
 * 键面随 E-71 前缀方案统一为 agentic.stream，matchIfMissing 语义不变）。既有
 * {@code travel.chat.stream.*} 键零触碰（ChatStreamProperties 旧类保留——红线⑬）。</p>
 *
 * <p>BG-2 新增声明面：Properties 绑定（零依赖类，knowledge 上下文安全）+ 健康探针
 * （传输参数状态面，零扫描 bean 注入——不破坏 BE-5b 硬约束，探针形态论证见
 * {@link AgenticStreamHealthIndicator} Javadoc）。</p>
 */
@AutoConfiguration
@ConditionalOnAgenticStream
@EnableConfigurationProperties(AgenticStreamProperties.class)
public class FrameworkStreamAutoConfiguration {

    /**
     * 健康探针嵌套装配：仅当 actuator 在类路径时注册；只依赖 Properties 零业务 bean
     * （knowledge 选择性装配上下文安全），参数自洽校验+回显（BG-2）。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.boot.actuate.health.HealthIndicator")
    static class StreamHealthConfiguration {

        @Bean
        @ConditionalOnMissingBean
        @ConditionalOnClass(name = "org.springframework.boot.actuate.health.HealthIndicator")
        public AgenticStreamHealthIndicator agenticStreamHealthIndicator(AgenticStreamProperties properties) {
            return new AgenticStreamHealthIndicator(properties);
        }
    }
}
