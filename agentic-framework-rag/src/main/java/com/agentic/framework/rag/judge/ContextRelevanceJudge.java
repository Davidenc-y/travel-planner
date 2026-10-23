package com.agentic.framework.rag.judge;

import com.agentic.framework.async.core.AgenticExecutors;
import com.agentic.framework.async.runner.LlmCallRunner;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 上下文相关性判定 SPI（BZ-1f）：input 与各注入段的相关性判定，结果 boolean[]（逐段）。
 *
 * <p>骨架统一提供：虚拟线程判定执行器+超时（LlmCallRunner 同宿主先例）+fail-open 全放行
 * （Judge 只做减法不做加法）+逐段截断；prompt/模型/键/超时值全部实现侧持有（E-126）。</p>
 */
public interface ContextRelevanceJudge {

    /** 判定专用执行器（虚拟线程；orTimeout 超时后底层调用可被丢弃）。 */
    ExecutorService JUDGE_EXECUTOR = AgenticExecutors.createVirtual("agentic-contextjudge-judge");

    /**
     * 判定本体：input 与各段（已截断）的相关性；解析失败等业务异常直接上抛由骨架 fail-open。
     */
    boolean[] judge(String input, List<String> segments);

    /** 单段截断上限（字符；&lt;=0=不截断）。 */
    default int segmentMaxChars() {
        return 0;
    }

    /** 判定超时毫秒（骨架取 max(1, 值)；实现持键）。 */
    default long timeoutMs() {
        return 0L;
    }

    /** fail-open 兜底结果：全段相关（放行）。 */
    static boolean[] failOpen(int segmentCount) {
        boolean[] all = new boolean[segmentCount];
        java.util.Arrays.fill(all, true);
        return all;
    }

    /** 逐段截断（上限内原样；超限截断加省略号）。 */
    static String truncate(String text, int maxChars) {
        if (text == null || maxChars <= 0 || text.length() <= maxChars) {
            return text == null ? "" : text;
        }
        return text.substring(0, maxChars) + "…";
    }

    /** 判定结果：relevance=逐段判定；fallback=true=fail-open 放行（非模型判定）；cause=根因。 */
    record Verdict(boolean[] relevance, boolean fallback, Throwable cause) {
    }

    /**
     * 骨架统一入口：截断→虚拟线程+超时判定→任何失败 fail-open 放行（带回因）。
     * 业务侧日志语义由 Verdict.cause 承接。
     */
    default Verdict judgeSafely(String input, List<String> segments) {
        int cap = segmentMaxChars();
        String safeInput = truncate(input, cap);
        List<String> safeSegments = segments == null ? List.of()
                : segments.stream().map(s -> truncate(s, cap)).toList();
        try {
            boolean[] relevance = LlmCallRunner.supplyWithTimeout("agentic-contextjudge", JUDGE_EXECUTOR,
                    Math.max(1, timeoutMs()), TimeUnit.MILLISECONDS,
                    () -> judge(safeInput, safeSegments)).join();
            return new Verdict(relevance, false, null);
        } catch (Exception e) {
            return new Verdict(failOpen(safeSegments.size()), true, e);
        }
    }
}
