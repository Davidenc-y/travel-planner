package com.agentic.framework.core.exec;

import org.springframework.beans.factory.DisposableBean;

/**
 * BD-3：注册表停机钩子（修订 2026-10-06 四问复审：原骨架 @PreDestroy static 永不触发，
 * 实例承接，调用 {@link ExecutorRegistry#shutdownAll}）。
 *
 * <p>BF-1（E-68）：装配改由 {@link FrameworkAsyncAutoConfiguration#executorRegistryLifecycle()}
 * 以 @Bean 注册（@ConditionalOnMissingBean 保护业务侧覆盖），原 @Component 退役防双注册（E-63）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public class ExecutorRegistryLifecycle implements DisposableBean {

    /** CO-E2：core 无 jakarta 依赖——@PreDestroy 改 DisposableBean 接口（Spring 容器同语义回调）。 */
    @Override
    public void destroy() {
        ExecutorRegistry.shutdownAll();
    }
}
