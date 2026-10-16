package com.agentic.framework.async.config;

import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 框架异步配置属性（BG-1，前缀 {@code agentic.async.*}——E-71 全覆盖铁律）。
 *
 * <p>面向新部署：外部项目引入依赖后以 {@code agentic.async.*} 键获得类型安全+IDE 提示。
 * 既有部署无 async 相关 travel.* 旧键（本模块零 @Value 消费，BG-1 实查），BG-5 兼容层
 * 对本模块为无操作（§六披露节点记录）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Validated
@ConfigurationProperties(prefix = "agentic.async")
public class AgenticAsyncProperties {

    /** 框架异步装配总开关（缺省 true=现状开；复合注解 @ConditionalOnAgenticAsync 同源消费）。 */
    private boolean enabled = true;

    /**
     * 健康快照池数上限（AgenticAsyncHealthIndicator 明细截断，防极端注册量拖重
     * /actuator/health 响应——修订「简化健康检查面」同源约束。约束：≥1，以 Javadoc 声明）。
     */
    @Min(1)
    private int healthDetailLimit = 20;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public int getHealthDetailLimit() {
        return healthDetailLimit;
    }

    public void setHealthDetailLimit(int healthDetailLimit) {
        this.healthDetailLimit = healthDetailLimit;
    }
}
