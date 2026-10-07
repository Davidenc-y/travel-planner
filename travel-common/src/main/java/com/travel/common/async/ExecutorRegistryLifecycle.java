package com.travel.common.async;

import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

/**
 * BD-3：注册表停机钩子（修订 2026-10-06 四问复审：原骨架 @PreDestroy static 永不触发，
 * 实例 @Component 承接——随包扫描装配，调用 {@link ExecutorRegistry#shutdownAll}）。
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Component
public class ExecutorRegistryLifecycle {

    @PreDestroy
    public void shutdown() {
        ExecutorRegistry.shutdownAll();
    }
}
