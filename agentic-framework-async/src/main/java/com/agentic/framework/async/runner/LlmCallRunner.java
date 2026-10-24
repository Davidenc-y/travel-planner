package com.agentic.framework.async.runner;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * BJ-3：LLM 超时调用统一模板（F23/zombie 管线语义单点化，E-91）。
 *
 * <p>机制三件套单点化：future 外置持有 + {@code orTimeout} + 超时 {@code cancel(true)}。
 * 消费侧（get/join/exceptionally/allOf/get(remaining)）语义与裸
 * {@code CompletableFuture.supplyAsync(...).orTimeout(...)} 完全一致——本类只在
 * 超时路径追加 cancel(true)（阻断未启动任务+取消登记，虚拟线程运行体不强行打断，
 * 与 FutureTask 载体面——QueryUnderstandingServiceImpl/HybridRagStrategy 的 P0⑲
 * R461 形态——分工不同，互不替代）。</p>
 *
 * <p>异常透传禁包装（E-91）：本类不捕获不改写任何异常；orTimeout 的
 * TimeoutException、supplier 原生异常经 CF 异常通道原样抵达消费侧。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public final class LlmCallRunner {

    private static final Logger LOG = LoggerFactory.getLogger(LlmCallRunner.class);

    private LlmCallRunner() {
    }

    /**
     * 无超时形（CA-3c/R14-1）：宿主裸 {@code CompletableFuture.supplyAsync} 的语义
     * 真正等价替身——仅命名观测（入口 debug）+ 异常统一 warn 后原样重抛（禁包装，
     * E-91），零超时零取消。<b>禁以 {@link #supplyWithTimeout} 传 0 充当无超时：
     * {@code orTimeout(0)}=立即超时灾难</b>。执行器由调用方显式给定（原 commonPool
     * 调用点传 {@code ForkJoinPool.commonPool()} 保持执行器语义等价）。
     */
    public static <T> CompletableFuture<T> supplyAsync(String name, ExecutorService executor,
            Supplier<T> supplier) {
        LOG.debug("[LlmCallRunner] async task start: name={}", name);
        return CompletableFuture.supplyAsync(() -> {
            try {
                return supplier.get();
            } catch (RuntimeException e) {
                LOG.warn("[LlmCallRunner] async task failed: name={}, error={}", name, e.getMessage());
                throw e;
            }
        }, executor);
    }

    /**
     * 非阻塞形：返回带超时护栏的 future（name 仅用于诊断日志辨识，不参与注册表）。
     * 超时→底层 future cancel(true)，消费侧按既有 catch/fallback 语义处理（R12 保持）。
     */
    public static <T> CompletableFuture<T> supplyWithTimeout(String name, ExecutorService executor,
            long timeout, TimeUnit unit, Supplier<T> supplier) {
        CompletableFuture<T> future = CompletableFuture.supplyAsync(supplier, executor);
        CompletableFuture<T> timed = future.orTimeout(timeout, unit);
        timed.whenComplete((result, error) -> {
            if (error instanceof TimeoutException) {
                future.cancel(true);
            }
        });
        return timed;
    }

    /**
     * 阻塞形：等价于 {@code supplyWithTimeout(...).get()}——保留 JDK get() 的
     * ExecutionException 载体语义（禁的是 Runner 追加包装，非 JDK 固有行为）；
     * 本批 11 实锚调用点均走非阻塞形+各自消费，本方法为骨架完备面（BJ-3 方案 §五）。
     */
    public static <T> T callWithTimeout(String name, ExecutorService executor,
            long timeout, TimeUnit unit, Supplier<T> supplier)
            throws InterruptedException, ExecutionException, TimeoutException {
        return supplyWithTimeout(name, executor, timeout, unit, supplier).get();
    }
}
