package com.agentic.framework.workflow.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 框架工作流配置属性（BG-4a，前缀 {@code agentic.workflow.*}——E-71 全覆盖铁律）。
 *
 * <p>面向新部署的声明面，缺省值镜像既有 {@code travel.trace.*} 键域缺省（BO-2b：legacy TraceProperties 已删，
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

    /** BK-3b：子代理规范序 4 键（agentic.workflow.subagents.*，缺省=现值——方案 §一白名单授权键族）。 */
    private final Subagents subagents = new Subagents();

    public Subagents getSubagents() {
        return subagents;
    }

    /** 子代理名规范序（M20-2 数据依赖序：route 消费 attraction 输出、budget 消费 route 输出）。 */
    public static class Subagents {

        private String preferenceAnalysis = "preference_analysis";

        private String attractionFilter = "attraction_filter";

        private String routeArrangement = "route_arrangement";

        private String budgetEstimation = "budget_estimation";

        public String getPreferenceAnalysis() {
            return preferenceAnalysis;
        }

        public void setPreferenceAnalysis(String preferenceAnalysis) {
            this.preferenceAnalysis = preferenceAnalysis;
        }

        public String getAttractionFilter() {
            return attractionFilter;
        }

        public void setAttractionFilter(String attractionFilter) {
            this.attractionFilter = attractionFilter;
        }

        public String getRouteArrangement() {
            return routeArrangement;
        }

        public void setRouteArrangement(String routeArrangement) {
            this.routeArrangement = routeArrangement;
        }

        public String getBudgetEstimation() {
            return budgetEstimation;
        }

        public void setBudgetEstimation(String budgetEstimation) {
            this.budgetEstimation = budgetEstimation;
        }

        /** 规范序视图（与 RoutingChatClient CANONICAL_ORDER 缺省等价）。 */
        public java.util.List<String> canonicalOrder() {
            return java.util.List.of(preferenceAnalysis, attractionFilter, routeArrangement, budgetEstimation);
        }
    }
}
