package com.agentic.framework.rag.support.cache;

import lombok.extern.slf4j.Slf4j;

// BW-10⑨：@Value 已迁 AgenticRagProperties（键不变，默认=原现值；BG-5 过渡期双读披露随迁作废）。
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * RAG 查询级进程内 TTL 缓存（B1.2：传输收敛与弹性化批次）
 *
 * <p>单例 @Component：ConcurrentHashMap（键 → 值+写入时间戳），过期清扫在写入时
 * 顺带执行（无后台线程），读路径惰性过期。TTL 默认 60s、上限 256 条（写入超限时
 * 按时间戳截断最旧条目）。</p>
 *
 * <p>开关 legacy 旧键 默认 true、legacy 旧键
 * 默认 60000；开关关闭时 get/put 双直通（零缓存行为）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
public class QueryTtlCache<T extends com.agentic.framework.rag.core.RetrievedDoc> {

    /** 缓存条目：检索结果 + 写入时间戳 + 插入序号（AR-11：时间戳并列时驱逐决胜） */
    private record TimestampedValue<T>(List<T> value, long timestamp, long seq) {
    }

    /** 缓存上限（写入时 size 截断） */
    static final int MAX_ENTRIES = 256;

    private final ConcurrentHashMap<String, TimestampedValue<T>> cache = new ConcurrentHashMap<>();

    /** 插入序号源（AR-11：同毫秒并列时间戳的确定性驱逐决胜） */
    private final AtomicLong seqCounter = new AtomicLong();

    private final boolean enabled;

    private final long ttlMs;

    /** BW-10⑨：Spring 装配入口（@Value 迁 AgenticRagProperties.QueryCache；键不变）。 */
    @org.springframework.beans.factory.annotation.Autowired
    public QueryTtlCache(com.agentic.framework.rag.config.AgenticRagProperties properties) {
        // BW-audit1：嵌套组非 bean（boot-only 装配断裂）——对齐 QueryCoalescer/QueryVectorCache 兄弟形态注外层取组
        this(properties.getQueryCache().isEnabled(), properties.getQueryCache().getTtlMs());
    }

    /** 测试/直构保留面（零 @Value）。 */
    public QueryTtlCache(
            boolean enabled,
            long ttlMs) {
        this.enabled = enabled;
        this.ttlMs = ttlMs;
    }


    /**
     * 命中且未过期返回缓存值；未命中 / 已过期 / 开关关闭返回 null（读时惰性过期）。
     */
    public List<T> get(String key) {
        if (!enabled) {
            return null;
        }
        TimestampedValue<T> hit = cache.get(key);
        if (hit == null) {
            return null;
        }
        if (System.currentTimeMillis() - hit.timestamp() > ttlMs) {
            cache.remove(key);
            return null;
        }
        return hit.value();
    }

    /**
     * 写入缓存（开关关闭或值为 null 时直通忽略）；写入时顺带清扫过期项并执行上限截断。
     */
    public void put(String key, List<T> value) {
        if (!enabled || value == null) {
            return;
        }
        long now = System.currentTimeMillis();
        cache.values().removeIf(v -> now - v.timestamp() > ttlMs);
        while (cache.size() >= MAX_ENTRIES) {
            evictOldest();
        }
        cache.put(key, new TimestampedValue<>(value, now, seqCounter.incrementAndGet()));
    }

    /**
     * CM-C1：全量失效（ETL 重索引广播订阅面）——清空内部 Map。线程安全
     * （ConcurrentHashMap.clear 原子）；开关关闭时直通无操作（与 get/put 双直通同形）。
     * 消息丢失退化为 TTL 过期（与 city-counts 口径一致）。
     */
    public void invalidateAll() {
        if (!enabled) {
            return;
        }
        int n = cache.size();
        cache.clear();
        log.info("[QueryTtlCache] invalidateAll: cleared={} entries", n);
    }

    /**
     * 简单 size 截断：淘汰时间戳最旧的一条；时间戳并列时淘汰插入序号最小者
     * （AR-11：确定性决胜——非并列态行为不变，n ≤ 256，写入路径 O(n) 可接受）
     */
    private void evictOldest() {
        Map.Entry<String, TimestampedValue<T>> oldest = null;
        for (Map.Entry<String, TimestampedValue<T>> entry : cache.entrySet()) {
            TimestampedValue<T> v = entry.getValue();
            if (oldest == null
                    || v.timestamp() < oldest.getValue().timestamp()
                    || (v.timestamp() == oldest.getValue().timestamp()
                        && v.seq() < oldest.getValue().seq())) {
                oldest = entry;
            }
        }
        if (oldest != null) {
            cache.remove(oldest.getKey());
        }
    }

    /** 当前条目数（包级可见，测试断言用） */
    int size() {
        return cache.size();
    }
}
