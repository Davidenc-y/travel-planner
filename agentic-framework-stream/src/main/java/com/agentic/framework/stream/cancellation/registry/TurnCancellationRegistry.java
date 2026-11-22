package com.agentic.framework.stream.cancellation.registry;

import com.agentic.framework.stream.cancellation.TurnCancellation;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * M6-40：在途轮次取消登记表（内存，key=clientMessageId，UUID 全局唯一）。
 *
 * <p>本地低延迟取消；跨实例由 Redis 中断标记兜底（{ns}:chat:interrupt:*）。
 * 生命周期：ChatService.runStream 开始 register、结束 remove；
 * 停止/新消息/断连调用 cancel。</p>
 */
public class TurnCancellationRegistry {

    private final ConcurrentMap<String, TurnCancellation> cancellations = new ConcurrentHashMap<>();
    /** P-BJ1：注册时间戳（nanoTime 单调钟），TTL 清扫判据 */
    private final ConcurrentMap<String, Long> registeredAt = new ConcurrentHashMap<>();

    /**
     * CS-A2（E-189 轮次尝试身份化）：注册=新尝试——新尝试换新实例替换旧映射，旧持有者持旧实例，
     * 其迟到 cancel/清理只作用于自身；跨尝试复用陈旧已取消令牌=遗留#6 亚秒竞态根源。
     */
    public TurnCancellation register(String clientMessageId) {
        if (clientMessageId == null || clientMessageId.isBlank()) {
            return TurnCancellation.NOOP;
        }
        // M6-42：令牌携带 key，供图内 TokenUsageInterceptor 从 RunnableConfig metadata 取 key 查登记
        registeredAt.putIfAbsent(clientMessageId, System.nanoTime());
        TurnCancellation fresh = new TurnCancellation(clientMessageId);
        cancellations.put(clientMessageId, fresh);
        return fresh;
    }

    /**
     * P-BJ1（BJ-5）：TTL 惰性清扫——超龄条目 cancel（dispose 在途订阅）+双表移除。
     *
     * @param ttlMillis 条目最大存活毫秒（agentic.stream.cancellation.ttl，缺省 600s；
     *                  设极大值即恢复无界旧行为=回退开关）
     * @return 清扫条目数
     */
    public int sweep(long ttlMillis) {
        if (ttlMillis <= 0) {
            return 0;
        }
        long cutoff = System.nanoTime() - ttlMillis * 1_000_000L;
        int[] swept = new int[1];
        registeredAt.forEach((key, at) -> {
            if (at < cutoff) {
                TurnCancellation c = cancellations.remove(key);
                if (registeredAt.remove(key, at) && c != null) {
                    c.cancel();
                    swept[0]++;
                }
            }
        });
        return swept[0];
    }

    public TurnCancellation get(String clientMessageId) {
        return cancellations.get(clientMessageId);
    }

    /** 取消并立即 dispose 在途订阅；返回是否存在该轮次 */
    public boolean cancel(String clientMessageId) {
        if (clientMessageId == null || clientMessageId.isBlank()) {
            return false;
        }
        TurnCancellation c = cancellations.get(clientMessageId);
        return c != null && c.cancel();
    }

    public void remove(String clientMessageId) {
        if (clientMessageId != null) {
            cancellations.remove(clientMessageId);
            registeredAt.remove(clientMessageId);
        }
    }

    /** CS-A2：条件移除——仅当 map 仍持有该实例（新尝试已替换时不误删新令牌）。 */
    public boolean remove(String clientMessageId, TurnCancellation expected) {
        return cancellations.remove(clientMessageId, expected);
    }
}
