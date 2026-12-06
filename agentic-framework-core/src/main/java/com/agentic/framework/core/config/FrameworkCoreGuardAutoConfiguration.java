package com.agentic.framework.core.config;

import com.agentic.framework.core.AgenticNamespace;
import com.agentic.framework.core.content.GuardProperties;
import com.agentic.framework.core.content.PatternProvider;
import com.agentic.framework.core.content.ToolOutputSanitizer;
import com.agentic.framework.core.guard.CircuitBreaker;
import com.agentic.framework.core.observe.DegradationRecorder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.core.env.Environment;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * CO-E3：框架 guard 框架件 AutoConfig 上提（chat-domain GuardDomainConfig 与 knowledge
 * KnowledgeSanitizerWiring 的 Binder 重叠面收敛；业务词表规则/业务实现仍留业务侧）。
 *
 * <p>全 @Bean @ConditionalOnMissingBean=业务侧覆盖双保险（业务 Wiring 恢复即接管）；
 * 条件类 @ConditionalOnAgenticCache 在 cache 模块=core 依赖方向不可引（CO-E3 精化披露：
 * core 版用标准 @ConditionalOnMissingBean 即够）。@Value 键 agentic.guard.*=框架命名
 * 命名空间（E-126 键引合规：框架持框架键）。程序化校验 ISE fail-fast 文案逐字随迁
 * （修订⑤⑤——BZ-1b 校验落业务侧设计由绑定上提而同步上移，非注解=零注解红线不破）。</p>
 */
@AutoConfiguration  // CV-H2②：Boot 3.5 @AutoConfiguration 无 proxyBeanMethods 元素（javap 3.5.0 实锚：value/before/beforeName/after/afterName 五元素）——@AliasFor(Configuration) 默认 proxy 面由 Boot 装配语义承载
@org.springframework.boot.context.properties.EnableConfigurationProperties(AgenticHealthProperties.class)  // CX-H5：健康探针超时属性（agentic.health.*）
public class FrameworkCoreGuardAutoConfiguration {

    /** CV-H8a：DegradationRecorder 自动装配（静态共享 install；宿主无 MeterRegistry=no-op）。 */
    @Bean(destroyMethod = "uninstall")
    @ConditionalOnMissingBean
    public DegradationRecorder degradationRecorder(ObjectProvider<MeterRegistry> registry) {
        DegradationRecorder r = new DegradationRecorder(registry.getIfAvailable());
        DegradationRecorder.install(r);
        return r;
    }

    /** BZ-1b：GuardProperties 绑定桥（prefix=agentic.guard；校验文案逐字随迁）。 */
    @Bean
    @ConditionalOnMissingBean
    public GuardProperties coreGuardProperties(Environment environment) {
        GuardProperties properties = Binder.get(environment)
                .bind("agentic.guard", Bindable.of(GuardProperties.class))
                .orElseGet(GuardProperties::new);
        GuardProperties.CircuitBreaker cb = properties.getCircuitBreaker();
        if (cb.getFailureThreshold() < 1 || cb.getOpenTimeoutMs() < 1) {
            throw new IllegalStateException(
                    "agentic.guard.circuit-breaker 配置校验失败: failure-threshold/open-timeout-ms 须 >= 1");
        }
        return properties;
    }

    /** BZ-1b（R4-2）/CV-H2②：词面单源=GuardProperties 绑定（@Value 双载退役——
     *  agentic.guard 与 travel.guard 两前缀同键经 GuardProperties Binder 单源；
     *  List 拼逗号串=PatternProvider 原始形态等价；role-line-prefixes=chat 域 committed 载体）。 */
    @Bean
    @ConditionalOnMissingBean
    public PatternProvider corePatternProvider(GuardProperties properties) {
        var pi = properties.getPromptInjection();
        return new PatternProvider(
                pi.getBlockKeywords() == null ? "" : String.join(",", pi.getBlockKeywords()),
                pi.getWarnKeywords() == null ? "" : String.join(",", pi.getWarnKeywords()),
                pi.getRoleLinePrefixes() == null ? "" : String.join(",", pi.getRoleLinePrefixes()));
    }

    @Bean
    @ConditionalOnMissingBean
    public ToolOutputSanitizer coreToolOutputSanitizer(PatternProvider patternProvider) {
        return new ToolOutputSanitizer(patternProvider);
    }

    @Bean
    @ConditionalOnMissingBean
    public CircuitBreaker.Registry coreCircuitBreakerRegistry(GuardProperties properties) {
        GuardProperties.CircuitBreaker cb = properties.getCircuitBreaker();
        return new CircuitBreaker.Registry(cb.getFailureThreshold(), cb.getWindowMs(),
                cb.getOpenTimeoutMs());
    }

    /** CX-A1：命名空间中立取值入口——业务侧注入本 bean 取前缀，禁止再以 @Value 直读 agentic.namespace（E-145 冻结面收缩）。 */
    @Bean
    @ConditionalOnMissingBean
    public AgenticNamespace agenticNamespace(Environment environment) {
        return AgenticNamespace.of(AgenticNamespace.resolve(environment));
    }
}
