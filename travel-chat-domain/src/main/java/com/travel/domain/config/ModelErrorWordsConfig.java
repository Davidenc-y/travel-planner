package com.travel.domain.config;

import com.travel.domain.service.support.ModelErrorWordsProperties;
import com.travel.domain.service.support.ModelQuotaExceptionSupport;
import jakarta.annotation.PostConstruct;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * CK-E9：词形表静态注册桥（Properties 绑定 → Support 静态词形面；GTN 显式注册库风格
 * 豁免先例——Support 静态 util 消费面 6 调用点零改动=调用面等价）。
 */
@Configuration
@EnableConfigurationProperties(ModelErrorWordsProperties.class)
public class ModelErrorWordsConfig {

    private final ModelErrorWordsProperties properties;

    public ModelErrorWordsConfig(ModelErrorWordsProperties properties) {
        this.properties = properties;
    }

    @PostConstruct
    void register() {
        ModelQuotaExceptionSupport.registerQuotaWords(properties.getQuota());
    }
}
