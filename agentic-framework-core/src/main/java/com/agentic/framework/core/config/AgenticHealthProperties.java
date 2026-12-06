package com.agentic.framework.core.config;

import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 框架健康探针配置属性（CX-H5，前缀 {@code agentic.health.*}）。
 *
 * <p>面向新部署：外部项目引入依赖后以 {@code agentic.health.*} 键获得类型安全 + IDE 提示。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Validated
@ConfigurationProperties(prefix = "agentic.health")
public class AgenticHealthProperties {

    /** 真探针（缓存 ping / 锁探针 / 检索后端 ping）的等待上限（毫秒）；{@code <= 0} = 直调不设包络。 */
    @Min(0)
    private long probeTimeoutMs = 1000;

    public long getProbeTimeoutMs() {
        return probeTimeoutMs;
    }

    public void setProbeTimeoutMs(long probeTimeoutMs) {
        this.probeTimeoutMs = probeTimeoutMs;
    }
}
