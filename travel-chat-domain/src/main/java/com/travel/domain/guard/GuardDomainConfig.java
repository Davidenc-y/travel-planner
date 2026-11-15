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

    // CO-E3：circuitBreakerRegistry/guardProperties/patternProvider/frameworkToolOutputSanitizer
    // 四框架件 bean 上提 core.FrameworkCoreGuardAutoConfiguration（@ConditionalOnMissingBean
    // 双保险=业务 Wiring 恢复即接管；程序化校验 ISE 文案逐字随迁）；本类保留业务实现面
    // （outputSanitizerPort+VocabFamily 规则族）。
    /** CL-B1：输出面外泄扫描 Port（业务实现复用 vocab-families exfiltration-block 词族；
     *  键控 travel.guard.output-scan.enabled 默认 false=观察期零行为回滚面；
     *  CO-C7：+action 构造参（observe|redact——committed redact=决策 3；回退=observe 一键）。 */
    @Bean
    public com.agentic.framework.core.content.OutputSanitizerPort outputSanitizerPort(
            com.agentic.framework.core.content.GuardProperties guardProperties,
            @Value("${travel.guard.output-scan.enabled:false}") boolean outputScanEnabled,
            @Value("${travel.guard.output-scan.action:observe}") String outputScanAction) {
        return new com.travel.domain.guard.VocabFamilyOutputSanitizer(guardProperties, outputScanEnabled, outputScanAction);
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
