package com.agentic.framework.workflow.config;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 框架工作流配置属性（BG-4a，前缀 {@code agentic.workflow.*}——E-71 全覆盖铁律）。
 *
 * <p>BU-12②：trace 三镜像键（trace-enabled/store/buffer-size）已删——真面=agentic.trace.*
 * （AgenticTraceProperties 单源）；本类不再镜像业务/他模块键域。
 * （历史声明面曾镜像 {@code travel.trace.*} 键域缺省，BO-2b：legacy TraceProperties 已删，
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



    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }




    /** BU-13①：子代理规范序（泛化 List——{@code agentic.workflow.subagent-order}，宿主
     * 显式配置业务名；缺省空=回落消费方静态规范序[M20-2 基线]）。 */
    private final java.util.List<String> subagentOrder = new java.util.ArrayList<>();

    public java.util.List<String> getSubagentOrder() {
        return subagentOrder;
    }
}
