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
    /** CV-A1（E-188）：cmid→尝试预留引用（传输层进入时 reserve，注册时消费绑定） */
    private final ConcurrentMap<String, String> reservedRefs = new ConcurrentHashMap<>();
    /** CV-A1（E-188）：attemptRef→令牌（断开回调按引用取消，禁按 cmid 裸寻址） */
    private final ConcurrentMap<String, TurnCancellation> byRef = new ConcurrentHashMap<>();

    /**
     * CV-A1（E-188）：预留尝试引用（请求进入传输层时调用）；同 cm 后到者覆盖。
     *
     * @return 全局唯一 attemptRef（cmid 为空/空白时返回的 ref 无绑定，cancelByRef 为无害空操作）
     */
    public String reserve(String clientMessageId) {
        return reserveRef(clientMessageId, java.util.UUID.randomUUID().toString());
    }

    /**
     * CV-A5：以调用方铸造的 attemptRef 预留（网关透传链路——控制器铸 UUID 经
     * attributes/X-Turn-Attempt 双通道携带，DELETE 按同 ref 定向取消）。
     *
     * @return 绑定后的 ref（入参空/空白时自铸兜底；cmid 为空/空白时 ref 无绑定）
     */
    public String reserveRef(String clientMessageId, String ref) {
        if (ref == null || ref.isBlank()) {
            ref = java.util.UUID.randomUUID().toString();
        }
        if (clientMessageId != null && !clientMessageId.isBlank()) {
            reservedRefs.put(clientMessageId, ref);
        }
        return ref;
    }

    /**
     * CV-A1（E-188）：注册=新尝试——新尝试换新实例替换旧映射并刷新登记时刻，绑定该 cm
     * 预留的尝试引用；旧持有者持旧实例，其迟到 cancel/清理只作用于自身；
     * 跨尝试复用陈旧已取消令牌=遗留#6 亚秒竞态根源。
     */
    public TurnCancellation register(String clientMessageId, long attemptEpoch) {
        if (clientMessageId == null || clientMessageId.isBlank()) {
            return TurnCancellation.NOOP;
        }
        // M6-42：令牌携带 key，供图内 TokenUsageInterceptor 从 RunnableConfig metadata 取 key 查登记
        String ref = reservedRefs.remove(clientMessageId);
        TurnCancellation fresh = new TurnCancellation(clientMessageId, attemptEpoch);
        cancellations.put(clientMessageId, fresh);
        registeredAt.put(clientMessageId, System.nanoTime());   // 新尝试刷新 TTL（原 putIfAbsent 会继承首次时刻）
        if (ref != null) {
            byRef.put(ref, fresh);
        }
        return fresh;
    }

    public TurnCancellation register(String clientMessageId) {
        return register(clientMessageId, TurnCancellation.ATTEMPT_UNKNOWN);
    }

    /** CV-A1（E-188）：按尝试引用取令牌（传输层断开回调专用寻址通道）。 */
    public TurnCancellation byRef(String attemptRef) {
        return attemptRef == null ? null : byRef.get(attemptRef);
    }

    /** CV-A4：显式"当前轮"令牌读取（供终态收口/断点清理按行内 epoch 定向副作用）。 */
    public TurnCancellation current(String clientMessageId) {
        return clientMessageId == null ? null : cancellations.get(clientMessageId);
    }

    /** CV-A1（E-188）：仅取消该尝试自身的令牌（传输层回调专用；已结束=无害）。 */
    public boolean cancelByRef(String attemptRef) {
        TurnCancellation c = byRef.get(attemptRef);
        boolean first = c != null && c.cancel();
        if (c != null) {
            byRef.remove(attemptRef, c);
        }
        return first;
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
                if (c != null) {
                    byRef.values().remove(c);   // CV-A1：同步清 byRef 中被扫令牌
                }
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

    /** CV-A1（E-188）：仅当当前令牌属于该尝试时取消（身份未知=通配为当前轮）。 */
    public boolean cancel(String clientMessageId, long attemptEpoch) {
        if (clientMessageId == null || clientMessageId.isBlank()) {
            return false;
        }
        TurnCancellation c = cancellations.get(clientMessageId);
        return c != null && c.matches(clientMessageId, attemptEpoch) && c.cancel();
    }

    /**
     * CV-A1：显式"当前轮"取消——仅限用户对当前轮的显式动作（停止按钮/新消息终止他轮）。
     */
    public boolean cancelCurrent(String clientMessageId) {
        if (clientMessageId == null || clientMessageId.isBlank()) {
            return false;
        }
        TurnCancellation c = cancellations.get(clientMessageId);
        return c != null && c.cancel();
    }

    public void remove(String clientMessageId) {
        if (clientMessageId != null) {
            TurnCancellation c = cancellations.remove(clientMessageId);
            registeredAt.remove(clientMessageId);
            if (c != null) {
                byRef.values().remove(c);   // CV-A1：同步清 ref
            }
        }
    }

    /** CS-A2：条件移除——仅当 map 仍持有该实例（新尝试已替换时不误删新令牌）。 */
    public boolean remove(String clientMessageId, TurnCancellation expected) {
        boolean removed = cancellations.remove(clientMessageId, expected);
        if (removed) {
            byRef.values().remove(expected);   // CV-A1：同步清 ref
        }
        return removed;
    }
}
