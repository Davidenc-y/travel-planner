package com.travel.common.sentinel;

import com.alibaba.cloud.sentinel.SentinelProperties;
import com.alibaba.cloud.sentinel.custom.SentinelDataSourceHandler;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureBefore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

/** CY-D3（E-18）：以遮蔽版顶替上游 SentinelDataSourceHandler（上游 bean 带 @ConditionalOnMissingBean，会让位）。 */
@AutoConfiguration
@AutoConfigureBefore(name = "com.alibaba.cloud.sentinel.custom.SentinelAutoConfiguration")
@ConditionalOnClass(name = "com.alibaba.cloud.sentinel.custom.SentinelDataSourceHandler")
@ConditionalOnProperty(name = "spring.cloud.sentinel.enabled", matchIfMissing = true)
public class MaskedSentinelAutoConfiguration {

    @Bean
    public SentinelDataSourceHandler sentinelDataSourceHandler(DefaultListableBeanFactory beanFactory,
                                                              SentinelProperties sentinelProperties,
                                                              Environment env) {
        return new MaskedSentinelDataSourceHandler(beanFactory, sentinelProperties, env);
    }
}
