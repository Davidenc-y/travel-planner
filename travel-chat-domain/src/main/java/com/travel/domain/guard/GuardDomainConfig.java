package com.travel.domain.guard;

import com.agentic.framework.core.guard.CircuitBreaker;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;

import java.util.List;

/**
 * M6-31：领域侧防护装配（熔断注册表）。
 *
 * <p>原 GuardConfig 因 RateLimitInterceptor（原属 travel-web-mvc，该模块已于 2026-09-14 D-1a 删除）留在 MVC 侧；本配置
 * 提供纯领域 Bean（CircuitBreaker.Registry），供 travel-planning 与未来
 * travel-stream-webflux 共用，避免领域模块反向依赖 MVC。</p>
 *
 * <p>BZ-1b（R3-1/R4-2）：GuardRule 三件套迁框架后的装配点——框架件零 Spring 注解，
 * 绑定与 @Value 键引全部落在本配置（键=agentic.guard.*，旧 travel.guard.* 经
 * NamespaceBridge 投影续命）；GuardService 由本桥 @Bean 装配（原 @Service 组件扫描等价）。</p>
 */
@Configuration
public class GuardDomainConfig {

    @Bean
    public CircuitBreaker.Registry circuitBreakerRegistry(
            com.agentic.framework.core.content.GuardProperties properties) {
        com.agentic.framework.core.content.GuardProperties.CircuitBreaker cb = properties.getCircuitBreaker();
        return new CircuitBreaker.Registry(cb.getFailureThreshold(), cb.getWindowMs(),
                cb.getOpenTimeoutMs());
    }

    /** BZ-1b（R1-4/R3-1）：框架 GuardProperties 绑定桥——prefix=agentic.guard，
     * 旧 travel.guard.* yml 键经 NamespaceBridge 投影同值（等价单源）；
     * 绑定后显式数值校验保持原 @Min(1) fail-fast 语义（框架零注解红线→校验落业务侧；
     * 非法值=启动失败，锚=ChatDomainPropertiesValidationTest）。 */
    @Bean
    public com.agentic.framework.core.content.GuardProperties guardProperties(Environment environment) {
        com.agentic.framework.core.content.GuardProperties properties = Binder.get(environment)
                .bind("agentic.guard",
                        Bindable.of(com.agentic.framework.core.content.GuardProperties.class))
                .orElseGet(com.agentic.framework.core.content.GuardProperties::new);
        com.agentic.framework.core.content.GuardProperties.CircuitBreaker cb = properties.getCircuitBreaker();
        if (cb.getFailureThreshold() < 1 || cb.getOpenTimeoutMs() < 1) {
            throw new IllegalStateException(
                    "agentic.guard.circuit-breaker 配置校验失败: failure-threshold/open-timeout-ms 须 >= 1");
        }
        return properties;
    }

    /** BZ-1b（R4-2）：@Value 落 @Bean 参数（键引=业务侧，框架持键=E-126 违例）。 */
    @Bean
    @SuppressWarnings("unchecked")
    public com.agentic.framework.core.content.PatternProvider patternProvider(
            @Value("${agentic.guard.prompt-injection.block-keywords:}") String blockKeywordsRaw,
            @Value("${agentic.guard.prompt-injection.warn-keywords:}") String warnKeywordsRaw) {
        return new com.agentic.framework.core.content.PatternProvider(blockKeywordsRaw, warnKeywordsRaw);
    }

    @Bean
    public com.agentic.framework.core.content.ToolOutputSanitizer frameworkToolOutputSanitizer(
            com.agentic.framework.core.content.PatternProvider patternProvider) {
        return new com.agentic.framework.core.content.ToolOutputSanitizer(patternProvider);
    }

    /** CL-B1：输出面外泄扫描 Port（业务实现复用 vocab-families exfiltration-block 词族；
     *  键控 travel.guard.output-scan.enabled 默认 false=观察期零行为回滚面）。 */
    @Bean
    public com.agentic.framework.core.content.OutputSanitizerPort outputSanitizerPort(
            com.agentic.framework.core.content.GuardProperties guardProperties,
            @Value("${travel.guard.output-scan.enabled:false}") boolean outputScanEnabled) {
        return new com.travel.domain.guard.VocabFamilyOutputSanitizer(guardProperties, outputScanEnabled);
    }

    /** BZ-1b（R3-1）：GuardService 装配桥——List&lt;GuardRule&gt; 收集业务规则（组件扫描），
     * 顺序执行+总开关键面与迁移前逐字节等价。 */
    @Bean
    public com.agentic.framework.core.content.GuardService guardService(
            com.agentic.framework.core.content.GuardProperties guardProperties,
            List<com.agentic.framework.core.content.GuardRule> rules) {
        return new com.agentic.framework.core.content.GuardService(guardProperties, rules);
    }
}
