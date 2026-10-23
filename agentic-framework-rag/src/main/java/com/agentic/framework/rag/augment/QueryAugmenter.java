package com.agentic.framework.rag.augment;

import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 查询增强 SPI（BZ-1e）：HYDE=单文本假设改写 / VARIANT=多变体扩展；
 * 结果统一 List&lt;String&gt;（HYDE 单元素）。prompt/模型/键全部实现侧持有（E-126）。
 *
 * <p>骨架统一提供 fail-open+可选超时入口 {@link #augmentSafely(String)}：
 * timeoutMs()&lt;=0=仅异常 fail-open（不启用超时=实现现状逐字节）；&gt;0=虚拟线程执行+
 * 超时中断回退。fallback 由实现侧提供（保留业务侧日志语义）。</p>
 */
public interface QueryAugmenter {

    /** 增强模式。 */
    enum Mode { HYDE, VARIANT }

    Mode mode();

    /** 原始 query → 增强结果（实现内部语义自定；骨架外层不再捕获 augment 异常）。 */
    List<String> augment(String rawQuery);

    /** 单次增强超时毫秒（&lt;=0=不启用超时骨架）。 */
    default long timeoutMs() {
        return 0L;
    }

    /** fail-open 兜底（空输入路径，cause=null）。 */
    default List<String> fallback(String rawQuery) {
        return fallback(rawQuery, null);
    }

    /** fail-open 兜底（超时/中断/异常路径携带根因，业务侧保留日志语义）。 */
    List<String> fallback(String rawQuery, Throwable cause);

    /** 骨架统一入口：空输入直落 fallback；异常 fail-open；启用超时则虚拟线程+限时。 */
    default List<String> augmentSafely(String rawQuery) {
        if (rawQuery == null || rawQuery.isBlank()) {
            return fallback(rawQuery, null);
        }
        long timeout = timeoutMs();
        if (timeout <= 0) {
            try {
                return augment(rawQuery);
            } catch (Exception e) {
                return fallback(rawQuery, e);
            }
        }
        FutureTask<List<String>> task = new FutureTask<>(() -> augment(rawQuery));
        Thread.ofVirtual().name("agentic-query-augment").start(task);
        try {
            return task.get(timeout, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            task.cancel(true);
            return fallback(rawQuery, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return fallback(rawQuery, e);
        } catch (ExecutionException e) {
            return fallback(rawQuery, e.getCause());
        }
    }
}
