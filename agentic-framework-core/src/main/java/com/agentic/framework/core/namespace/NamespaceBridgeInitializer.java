package com.agentic.framework.core.namespace;

import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * R5 桥接器注册通道（BL-1a）：spring.factories ApplicationContextInitializer——
 * 在 refresh 前把桥接器挂入 {@code context.addBeanFactoryPostProcessor}，使其于
 * ConfigurationClassPostProcessor（@Conditional 求值者）之前执行
 * （P0㉒ 时序铁律的运行时落点；AutoConfiguration.imports @Bean 通道不可达此时序）。
 */
public class NamespaceBridgeInitializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        context.addBeanFactoryPostProcessor(new NamespaceBridgePostProcessor(context.getEnvironment()));
    }
}
