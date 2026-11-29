package com.agentic.framework.lock.config;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 框架锁配置属性（BG-2，前缀 {@code agentic.lock.*}——E-71 全覆盖铁律）。
 *
 * <p>面向新部署的声明面。既有部署迁移期旧键已退役，现单读 `agentic.*`；迁移期旧键经 NamespaceBridge 桥接投影为
 * {@code agentic.lock.*} 续命（红线⑧ 零触碰，E-33 缺省关语义不变）；
 * BG-5 兼容层 @Value 双读路径已废止（CT-A4 对齐单读终态，不再接线；同一决策点禁混用两种机制）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Validated
@ConfigurationProperties(prefix = "agentic.lock")
public class AgenticLockProperties {

    /** 框架锁装配总开关（缺省 true=现状开；复合注解 @ConditionalOnAgenticLock 同源消费）。 */
    private boolean enabled = true;

    /**
     * 健康探针锁业务键（AgenticLockHealthIndicator 每次健康检查经 LockPort 主适配器
     * 执行一次 executeWithLock 即获即释；键独立于业务命名空间，无碰撞面）。
     */
    @NotBlank
    private String healthProbeKey = "agentic:health:lock";

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getHealthProbeKey() {
        return healthProbeKey;
    }

    public void setHealthProbeKey(String healthProbeKey) {
        this.healthProbeKey = healthProbeKey;
    }
}
