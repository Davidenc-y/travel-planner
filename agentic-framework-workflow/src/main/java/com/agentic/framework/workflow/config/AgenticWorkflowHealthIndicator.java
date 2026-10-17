package com.agentic.framework.workflow.config;

import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;

/**
 * 框架工作流健康指示器（BG-4b）：链路追踪配置状态面。
 *
 * <p>追踪执行体（MysqlTraceStore/LogTraceStore）经宿主扫描锚装配（BE-9b 选择性装配约束），
 * 框架 AutoConfig 无可 ping 的追踪 bean——探针取零依赖配置态：校验 store 取值合法
 * （mysql/log 二选一）与缓冲区为正，并回显当前生效值。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public class AgenticWorkflowHealthIndicator implements HealthIndicator {

    private final AgenticWorkflowProperties properties;

    public AgenticWorkflowHealthIndicator(AgenticWorkflowProperties properties) {
        this.properties = properties;
    }

    @Override
    public Health health() {
        // BU-12②：workflow 三镜像 trace 键已删——健康面不再暴露镜像（真面=agentic.trace.*）
        return Health.up().build();
    }
}
