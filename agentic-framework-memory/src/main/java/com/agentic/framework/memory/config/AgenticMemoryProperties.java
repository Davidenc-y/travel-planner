package com.agentic.framework.memory.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 框架记忆配置属性（BG-4b，前缀 {@code agentic.memory.*}——E-71 全覆盖铁律）。
 *
 * <p>面向新部署的声明面，缺省值镜像既有业务键（迁移期旧键已退役，现单读 `agentic.*`）
 * （ShortTermMemoryProperties，旧类保留不删——红线⑬ 精神）。title/session/idempotency
 * 三附属前缀与旧键族（@Value 直读）不纳入本声明面。既有部署
 * 旧键经 NamespaceBridge 重写投影继续生效（BG-5 兼容层 @Value 双读已废止，CT-A4 对齐单读终态；§六披露）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Validated
@ConfigurationProperties(prefix = "agentic.memory")
public class AgenticMemoryProperties {

    /** 框架记忆装配总开关（缺省 true=现状开；复合注解 @ConditionalOnAgenticMemory 同源消费）。 */
    private boolean enabled = true;

    // CY-E6b 后记（GATE-E 修复）：maxTurns/historyMaxTokens 两零消费字段退役时，其 @Min(1) 与
    // javadoc 未随删——悬空注解语法挂上 isEnabled()，校验 Boolean 触发 HV000030 绑定炸
    // （crawl AppTest 全上下文实证；本地 ValidationTest 已随字段退役删除，此为唯一绑定触发点）。
    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

}
