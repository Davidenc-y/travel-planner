package com.agentic.framework.lock.config;

import com.agentic.framework.core.exec.HealthProbe;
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

    /** 超时包络写入的明细键（仅超时/中断结果携带）。 */
    private static final String TIMEOUT_DETAIL_KEY = "lock";

    private final ObjectProvider<LockPort> lockPortProvider;
    private final String probeKey;
    private final long probeTimeoutMs;

    public AgenticLockHealthIndicator(ObjectProvider<LockPort> lockPortProvider, String probeKey, long probeTimeoutMs) {
        this.lockPortProvider = lockPortProvider;
        this.probeKey = probeKey;
        this.probeTimeoutMs = probeTimeoutMs;
    }

    @Override
    public Health health() {
        LockPort lockPort = lockPortProvider.getIfAvailable();
        if (lockPort == null) {
            return Health.unknown().withDetail("reason", "no LockPort bean in context").build();
        }
        String adapter = lockPort.getClass().getSimpleName();
        // CX-H5：真探针限时——Redis 适配器不可达时锁往返会阻塞到连接超时，拖垮 /actuator/health 的响应
        Health probe = HealthProbe.withTimeout(() -> ping(lockPort, adapter), probeTimeoutMs, TIMEOUT_DETAIL_KEY);
        // 超时/中断结果由包络生成、无异常对象：补适配器名明细；其余结果已在探针内带全明细与异常，原样透出
        return probe.getDetails().containsKey(TIMEOUT_DETAIL_KEY)
                ? new Health.Builder(probe.getStatus(), probe.getDetails()).withDetail("adapter", adapter).build()
                : probe;
    }

    private Health ping(LockPort lockPort, String adapter) {
        try {
            String result = lockPort.executeWithLock(probeKey, () -> "acquired");
            return Health.up()
                    .withDetail("adapter", adapter)
                    .withDetail("probe", result)
                    .build();
        } catch (Exception ex) {
            return Health.down(ex)
                    .withDetail("adapter", adapter)
                    .build();
        }
    }
}
