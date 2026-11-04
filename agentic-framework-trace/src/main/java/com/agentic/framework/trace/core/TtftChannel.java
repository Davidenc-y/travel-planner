package com.agentic.framework.trace.core;

import com.agentic.framework.core.util.LruTtlCache;

/**
 * T-3a：TTFT requestId 键控旁路通道。
 *
 * <p>背景：S-B7 经 TraceContext ThreadLocal holder 写 ttftMs，执行/回调线程与
 * TraceAspect begin 线程不一致时 {@code active=false} 静默跳过（chat 行 ttft 3/14
 * 非空的疑似根因）。本通道复刻 {@link ModelRouteTracker} record/take（取走即移除）
 * 先例：执行器无条件双写（holder 保留 + 通道兜底），AgentTraceCollector.end 组装时
 * holder 优先、通道兜底。E-48 合规：requestId 键控 ConcurrentHashMap，非 ThreadLocal。</p>
 */
public final class TtftChannel {

    /** 安全阀容量（CK-E4 语义升级：超限 LRU 淘汰最旧条目，替代原 clear() 整清——未消费的
     *  近期条目不再被无辜清空；库风格静态注册表面=E2/D4 边界豁免形态） */
    static final int MAX_ENTRIES = 1024;

    /** TTL 择一披露：原实现无 TTL（条目存活至 take 或整清）；10min=轮级消费窗上限
     *  （AgentTraceCollector.end 即取即删，正常轮秒级；10min 仅兜底异常路径泄漏）。 */
    static final long TTL_MILLIS = 10 * 60 * 1000L;

    private static final LruTtlCache<String, Long> TTFTS = new LruTtlCache<>(MAX_ENTRIES, TTL_MILLIS);

    private TtftChannel() {
    }

    public static void record(String requestId, long ttftMs) {
        if (requestId == null || requestId.isBlank()) {
            return;
        }
        // U-1b 分支B：first-ttft-wins——多节点重复 record 不覆盖首次值，与"首 token"语义对齐
        // （交叉审查③语义修正）。LruTtlCache 无 putIfAbsent：同监视器（cache 内在锁）复合操作
        // 保留原子性（get+put 同步块=原 putIfAbsent 等价）。
        synchronized (TTFTS) {
            if (TTFTS.get(requestId) == null) {
                TTFTS.put(requestId, ttftMs);
            }
        }
    }

    /** 取走即移除（无则 null）；仅 AgentTraceCollector.end 消费（同监视器复合=单次取走）。 */
    public static Long take(String requestId) {
        if (requestId == null) {
            return null;
        }
        synchronized (TTFTS) {
            Long v = TTFTS.get(requestId);
            if (v != null) {
                TTFTS.remove(requestId);
            }
            return v;
        }
    }
}
