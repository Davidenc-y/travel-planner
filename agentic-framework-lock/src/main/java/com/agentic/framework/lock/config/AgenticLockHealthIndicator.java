package com.agentic.framework.lock.config;

import com.agentic.framework.lock.core.LockPort;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;

/**
 * 框架锁健康指示器（BG-2）：LockPort ping——经当前主适配器执行一次即获即释探针锁。
 *
 * <p>NoOp 适配器=进程内串行即返；Redisson/Setnx 适配器=真实锁往返（轻量单键）。
 * 上下文无 LockPort bean 时报 unknown（AutoConfig 兜底 noOpLockPort 缺位属自定义覆盖形态）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public class AgenticLockHealthIndicator implements HealthIndicator {

    private final ObjectProvider<LockPort> lockPortProvider;
    private final String probeKey;

    public AgenticLockHealthIndicator(ObjectProvider<LockPort> lockPortProvider, String probeKey) {
        this.lockPortProvider = lockPortProvider;
        this.probeKey = probeKey;
    }

    @Override
    public Health health() {
        LockPort lockPort = lockPortProvider.getIfAvailable();
        if (lockPort == null) {
            return Health.unknown().withDetail("reason", "no LockPort bean in context").build();
        }
        try {
            String result = lockPort.executeWithLock(probeKey, () -> "acquired");
            return Health.up()
                    .withDetail("adapter", lockPort.getClass().getSimpleName())
                    .withDetail("probe", result)
                    .build();
        } catch (Exception ex) {
            return Health.down(ex)
                    .withDetail("adapter", lockPort.getClass().getSimpleName())
                    .build();
        }
    }
}
