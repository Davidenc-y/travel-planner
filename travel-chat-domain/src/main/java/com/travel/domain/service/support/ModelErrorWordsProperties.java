package com.travel.domain.service.support;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * CK-E9：模型错误 403 词形表载体（travel.ai.model-error-words.*；自
 * ModelQuotaExceptionSupport 字面迁入=同值零行为差异；删键=代码缺省旧语义回退）。
 * 静态注册面=Support 静态词形消费（GTN 显式注册库风格豁免先例——E2/D4 边界声明）。
 */
@ConfigurationProperties(prefix = "travel.ai.model-error-words")
public class ModelErrorWordsProperties {

    /** 403 额度类词形（缺省=旧字面 quota,arrears 同值回退） */
    private List<String> quota = List.of("quota", "arrears");

    /** 403 不可用类词形（空=业务侧 403 否定式语义承载——非词表式，预检披露面） */
    private List<String> unavailable = List.of();

    public List<String> getQuota() {
        return quota;
    }

    public void setQuota(List<String> quota) {
        this.quota = quota;
    }

    public List<String> getUnavailable() {
        return unavailable;
    }

    public void setUnavailable(List<String> unavailable) {
        this.unavailable = unavailable;
    }
}
