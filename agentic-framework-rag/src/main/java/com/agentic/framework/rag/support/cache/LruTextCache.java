package com.agentic.framework.rag.support.cache;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 文本 LRU 缓存（BZ-1e）：access-order LinkedHashMap 容量驱逐 + 可选 TTL 惰性过期 +
 * 仅成功（非空白）结果可写——与宿主既有 access-order 先例同构（QueryVectorCache 参照）。
 *
 * <p>中立性：容量 0=全关（get/put 零交互）；键值均为调用方语义。</p>
 */
public class LruTextCache {

    private final Map<String, String> store;
    private final Map<String, Long> expiresAt;
    private final int capacity;
    private final long ttlMs;

    public LruTextCache(int capacity, long ttlMs) {
        this.capacity = capacity;
        this.ttlMs = ttlMs;
        this.store = Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                return capacity > 0 && size() > capacity;
            }
        });
        this.expiresAt = ttlMs > 0 ? new ConcurrentHashMap<>() : null;
    }

    /** 命中返回缓存值；未命中/容量关/已过期返回 null（过期惰性清除）。 */
    public String get(String key) {
        if (capacity <= 0 || key == null) {
            return null;
        }
        String value = store.get(key);
        if (value == null) {
            return null;
        }
        if (expiresAt != null && System.currentTimeMillis() > expiresAt.getOrDefault(key, Long.MAX_VALUE)) {
            store.remove(key);
            expiresAt.remove(key);
            return null;
        }
        return value;
    }

    /** 仅成功（非 null/非空白）结果入缓存；容量 0=零交互。 */
    public void put(String key, String value) {
        if (capacity <= 0 || key == null || value == null || value.isBlank()) {
            return;
        }
        store.put(key, value);
        if (expiresAt != null) {
            expiresAt.put(key, System.currentTimeMillis() + ttlMs);
        }
    }
}
