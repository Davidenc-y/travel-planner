package com.agentic.framework.core.content;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 安全防护配置（BZ-1b 直迁，结构与缺省值和宿主原类逐字节等价）：
 * 对应 yml {@code agentic.guard.*}（键引用属业务侧装配，经 NamespaceBridge 投影旧键续命）。
 *
 * <p>中立性：纯 @Data 载体零 Spring 注解——绑定（Binder/@EnableConfigurationProperties）
 * 由业务侧 @Bean 执行。</p>
 */
@Data
public class GuardProperties {

    /** 总开关；false → 全部防护关闭（回滚开关） */
    private boolean enabled = true;

    private PromptInjection promptInjection = new PromptInjection();

    private Toxicity toxicity = new Toxicity();

    private CircuitBreaker circuitBreaker = new CircuitBreaker();

    @Data
    public static class PromptInjection {
        private boolean enabled = true;
        private List<String> blockKeywords = new ArrayList<>();
        private List<String> warnKeywords = new ArrayList<>();
    }

    /** CA-4a/E-131：毒性防线嵌套段——框架持结构零词值（词表由 yml 投影注入）；
     * 独立子开关=规则级回退粒度；开启态空表由业务规则 fail-fast（与 PromptInjection 同构）。 */
    @Data
    public static class Toxicity {
        private boolean enabled = true;
        private List<String> blockKeywords = new ArrayList<>();
    }

    @Data
    public static class CircuitBreaker {
        private int failureThreshold = 3;
        private long windowMs = 60_000;
        private long openTimeoutMs = 15_000;
    }
}
