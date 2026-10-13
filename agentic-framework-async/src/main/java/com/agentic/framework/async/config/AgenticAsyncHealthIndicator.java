package com.agentic.framework.async.config;

import com.agentic.framework.async.core.ExecutorRegistry;
import com.agentic.framework.async.core.PoolSnapshot;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;

import java.util.List;

/**
 * 框架异步健康指示器（BG-1）：线程池注册表快照（ExecutorRegistry.snapshot 只读面）。
 *
 * <p>明细按 {@code agentic.async.health-detail-limit}（缺省 20）截断防响应劣化；
 * 纯内存快照零 IO，恒 UP（注册表为进程内静态结构，空表亦是合法形态）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public class AgenticAsyncHealthIndicator implements HealthIndicator {

    private final int detailLimit;

    public AgenticAsyncHealthIndicator(int detailLimit) {
        this.detailLimit = Math.max(1, detailLimit);
    }

    @Override
    public Health health() {
        List<PoolSnapshot> snapshot = ExecutorRegistry.snapshot();
        Health.Builder builder = Health.up()
                .withDetail("poolsTotal", snapshot.size());
        if (snapshot.size() > detailLimit) {
            builder.withDetail("pools", snapshot.subList(0, detailLimit));
            builder.withDetail("truncated", true);
        } else {
            builder.withDetail("pools", snapshot);
        }
        return builder.build();
    }
}
