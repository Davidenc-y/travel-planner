package com.travel.knowledge.memory;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * CK-C4：会话上下文保留期属性类（键 travel.rag.session-context.retention-days；
 * 原 @Value 字段退役——逐调用读=Nacos 改值即时生效；缺省 0=关=E-33 回退面）。
 */
@Component
@ConfigurationProperties(prefix = "travel.rag.session-context")
public class SessionContextRetentionProperties {

    private int retentionDays = 0;

    public int getRetentionDays() {
        return retentionDays;
    }

    public void setRetentionDays(int retentionDays) {
        this.retentionDays = retentionDays;
    }
}
