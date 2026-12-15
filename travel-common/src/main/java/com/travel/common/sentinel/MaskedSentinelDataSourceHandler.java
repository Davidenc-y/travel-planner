package com.travel.common.sentinel;

import com.alibaba.cloud.sentinel.SentinelProperties;
import com.alibaba.cloud.sentinel.custom.SentinelDataSourceHandler;
import com.alibaba.cloud.sentinel.datasource.config.AbstractDataSourceProperties;
import org.springframework.beans.factory.support.BeanDefinitionBuilder;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.core.env.Environment;

/** CY-D3（E-18）：把 Nacos 数据源的工厂 bean 换成遮蔽版；其余数据源类型原样交上游处理。 */
public class MaskedSentinelDataSourceHandler extends SentinelDataSourceHandler {

    public MaskedSentinelDataSourceHandler(DefaultListableBeanFactory beanFactory,
                                           SentinelProperties sentinelProperties, Environment env) {
        super(beanFactory, sentinelProperties, env);
    }

    @Override
    protected BeanDefinitionBuilder parseBeanDefinition(final AbstractDataSourceProperties dataSourceProperties,
                                                       String dataSourceName) {
        BeanDefinitionBuilder builder = super.parseBeanDefinition(dataSourceProperties, dataSourceName);
        if ("com.alibaba.cloud.sentinel.datasource.factorybean.NacosDataSourceFactoryBean"
                .equals(dataSourceProperties.getFactoryBeanName())) {
            // 02 片段笔误修正：BeanDefinitionBuilder 无 setBeanClass——经 getBeanDefinition() 落
            builder.getBeanDefinition().setBeanClass(MaskingNacosDataSourceFactoryBean.class);
        }
        return builder;
    }
}
