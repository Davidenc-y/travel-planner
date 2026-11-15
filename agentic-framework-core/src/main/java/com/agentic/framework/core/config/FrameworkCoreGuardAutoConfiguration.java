package com.agentic.framework.core.config;

import com.agentic.framework.core.content.GuardProperties;
import com.agentic.framework.core.content.PatternProvider;
import com.agentic.framework.core.content.ToolOutputSanitizer;
import com.agentic.framework.core.guard.CircuitBreaker;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;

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
@Configuration
public class FrameworkCoreGuardAutoConfiguration {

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

    /** BZ-1b（R4-2）：@Value 落 @Bean 参数（agentic.guard.*=框架键框架持，E-126 合规）。 */
    @Bean
    @ConditionalOnMissingBean
    public PatternProvider corePatternProvider(
            @Value("${agentic.guard.prompt-injection.block-keywords:}") String blockKeywordsRaw,
            @Value("${agentic.guard.prompt-injection.warn-keywords:}") String warnKeywordsRaw) {
        return new PatternProvider(blockKeywordsRaw, warnKeywordsRaw);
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
}
