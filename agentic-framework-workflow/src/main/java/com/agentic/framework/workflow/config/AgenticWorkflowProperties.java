package com.agentic.framework.workflow.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 框架工作流配置属性（BG-4a，前缀 {@code agentic.workflow.*}——E-71 全覆盖铁律）。
 *
 * <p>面向新部署的声明面，缺省值镜像既有 {@code travel.trace.*}（TraceProperties，旧类保留
 * 不删——红线⑬ 精神）。cancellation 通道旋钮留旧类（跨实例广播为部署面配置，暂不纳入
 * 框架声明面）。既有部署旧键经 BG-5 兼容层双读继续生效（§六披露）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Validated
@ConfigurationProperties(prefix = "agentic.workflow")
public class AgenticWorkflowProperties {

    /** 框架工作流装配总开关（缺省 true=现状开；复合注解 @ConditionalOnAgenticWorkflow 同源消费）。 */
    private boolean enabled = true;

    /** 链路追踪开关镜像（travel.trace.enabled 缺省 true）。 */
    private boolean traceEnabled = true;

    /** 追踪存储镜像（travel.trace.store 缺省 mysql；log=mysql 二选一）。 */
    private String traceStore = "mysql";

    /** 追踪缓冲区镜像（travel.trace.buffer-size 缺省 1024）。 */
    private int traceBufferSize = 1024;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isTraceEnabled() {
        return traceEnabled;
    }

    public void setTraceEnabled(boolean traceEnabled) {
        this.traceEnabled = traceEnabled;
    }

    public String getTraceStore() {
        return traceStore;
    }

    public void setTraceStore(String traceStore) {
        this.traceStore = traceStore;
    }

    public int getTraceBufferSize() {
        return traceBufferSize;
    }

    public void setTraceBufferSize(int traceBufferSize) {
        this.traceBufferSize = traceBufferSize;
    }
}
