package com.agentic.framework.core.exec;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

import org.springframework.boot.actuate.health.Health;

/**
 * CX-H5（S-8）：健康探针超时包络。依赖方不可达时，真探针（缓存 ping / 锁探针 / 检索后端 ping）会阻塞到各自的
 * 连接超时，拖垮 {@code /actuator/health} 的响应；本类把探针提交到命名虚拟线程执行器并限时等待。
 *
 * <p>语义：{@code timeoutMs <= 0} 直调（不设包络）；超时返回 {@code DOWN} 并附 {@code name -> "timeout>Nms"} 明细，
 * 同时取消探针任务（超时路径必须取消，避免悬挂线程堆积）；探针抛出的异常原样转为 {@code DOWN(cause)}。
 * 执行器经 {@link AgenticExecutors#sharedVirtual} 取用（登记于 {@link ExecutorRegistry}，随
 * {@link ExecutorRegistry#shutdownAll()} 关停后按需重建，同一 JVM 内多上下文可用）。</p>
 */
public final class HealthProbe {

    /** 执行器登记名（线程名形态 {@code agentic-health-probe-N}，与仓内其余命名执行器同款）。 */
    private static final String POOL_NAME = "health-probe";

    private HealthProbe() {
    }

    /**
     * 在限时内执行探针。
     *
     * @param probe     真探针（在专用线程上运行；其返回值原样透出）
     * @param timeoutMs 等待上限（毫秒）；{@code <= 0} 表示直调
     * @param name      明细键（超时时写入 {@code "timeout>Nms"}）
     * @return 探针结果；超时为 {@code DOWN}
     */
    public static Health withTimeout(Supplier<Health> probe, long timeoutMs, String name) {
        if (probe == null) {
            return Health.unknown().withDetail(name, "no probe").build();
        }
        if (timeoutMs <= 0) {
            return invoke(probe);
        }
        Future<Health> future;
        try {
            future = AgenticExecutors.sharedVirtual(POOL_NAME).submit(() -> invoke(probe));
        } catch (RejectedExecutionException ex) {
            return invoke(probe);   // 执行器正在关停（上下文收尾）：退回直调
        }
        try {
            return future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException ex) {
            future.cancel(true);
            return Health.down().withDetail(name, "timeout>" + timeoutMs + "ms").build();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            return Health.down().withDetail(name, "interrupted").build();
        } catch (ExecutionException ex) {
            return Health.down(ex.getCause() != null ? ex.getCause() : ex).build();
        }
    }

    private static Health invoke(Supplier<Health> probe) {
        try {
            Health health = probe.get();
            return health != null ? health : Health.unknown().withDetail("probe", "null result").build();
        } catch (Exception ex) {
            return Health.down(ex).build();
        }
    }
}
