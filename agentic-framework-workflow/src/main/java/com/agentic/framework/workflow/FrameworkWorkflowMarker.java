package com.agentic.framework.workflow;

/**
 * BE-9b：工作流包扫描锚（PlanningApplication scanBasePackageClasses 挂接；ChatStreamMarker 同款模式）。
 * 框架模块自身零成员——迁移时此处编译失败而非 Bean 静默丢失。
 */
public final class FrameworkWorkflowMarker {
    private FrameworkWorkflowMarker() {
    }
}
