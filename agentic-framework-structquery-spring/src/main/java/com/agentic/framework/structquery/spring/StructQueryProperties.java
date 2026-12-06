package com.agentic.framework.structquery.spring;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * CN-D4a：结构化查询装配属性（E-71 前缀形态 {@code prefix = "agentic.structquery"}）。
 *
 * <p>enabled 默认 false（matchIfMissing=false 同向）=骨架休眠态（E-175 深度嵌套禁启律
 * 与 D 系闸面一致；开启须专页实弹）。后续 D4b+ 单元在此扩字段（每键三件套 E-164）。</p>
 */
// 注解保持字面量形态（E-71/E-109 门禁的识别锚）；须与下方 PREFIX 常量相等（E-145b 门禁）
@ConfigurationProperties(prefix = "agentic.structquery")
public class StructQueryProperties {

    /** 绑定前缀（框架键面单源：宿主经本常量引用，不在业务码里直写 agentic.* 键——E-145）。 */
    public static final String PREFIX = "agentic.structquery";

    /** 装配总开关（默认 false=休眠；true=装配面激活，D 系开闸前置） */
    private boolean enabled = false;

    /** CW-C2b：计划驱动编译开关（兼容平铺 plan-enabled 与嵌套 plan.enabled；默认 false=SqlTemplateCompiler 旧路径）。 */
    private boolean planEnabled = false;

    private Plan plan = new Plan();

    public static class Plan {
        private boolean enabled = false;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }

    public Plan getPlan() {
        return plan;
    }

    public void setPlan(Plan plan) {
        this.plan = plan == null ? new Plan() : plan;
    }

    public boolean isPlanEnabled() {
        return planEnabled || (plan != null && plan.isEnabled());
    }

    public void setPlanEnabled(boolean planEnabled) {
        this.planEnabled = planEnabled;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /** CW-C6：业务侧外置提示词规则行（注入 structquery_spec.st 的 {{promptNotes}} 占位）。 */
    private java.util.List<String> promptNotes = java.util.List.of();

    public java.util.List<String> getPromptNotes() {
        return promptNotes;
    }

    public void setPromptNotes(java.util.List<String> promptNotes) {
        this.promptNotes = promptNotes == null ? java.util.List.of() : promptNotes;
    }
}
