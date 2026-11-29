package com.agentic.framework.structquery.spring;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * CN-D4a：结构化查询装配属性（E-71 前缀形态 {@code prefix = "agentic.structquery"}）。
 *
 * <p>enabled 默认 false（matchIfMissing=false 同向）=骨架休眠态（E-175 深度嵌套禁启律
 * 与 D 系闸面一致；开启须专页实弹）。后续 D4b+ 单元在此扩字段（每键三件套 E-164）。</p>
 */
@ConfigurationProperties(prefix = "agentic.structquery")
public class StructQueryProperties {

    /** 装配总开关（默认 false=休眠；true=装配面激活，D 系开闸前置） */
    private boolean enabled = false;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }
}
