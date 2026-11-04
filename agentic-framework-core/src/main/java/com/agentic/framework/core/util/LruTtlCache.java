package com.agentic.framework.core.util;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 线程安全的 LRU + TTL 缓存（CI-D4：自 travel-crawl 私有副本逐字下沉泛型化，F115 T4 蓝本）：
 * 访问序淘汰 + 过期淘汰。
 * 框架中立纯 POJO（零 Spring 注解零词表），宿主业务自行实例化。
 * 首用途=Wikidata 实体结果缓存（默认 7 天），减少重复请求。
 *
 * @param <K> 键类型
 * @param <V> 值类型
 */
public class LruTtlCache<K, V> {

    private final long ttlMillis;
    private final LinkedHashMap<K, Entry<V>> map;

    public LruTtlCache(int capacity, long ttlMillis) {
        this.ttlMillis = ttlMillis;
        this.map = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<K, Entry<V>> eldest) {
                return size() > capacity;
            }
        };
    }

    public synchronized V get(K key) {
        Entry<V> e = map.get(key);
        if (e == null) {
            return null;
        }
        if (System.currentTimeMillis() > e.expireAt) {
            map.remove(key);
            return null;
        }
        return e.value;
    }

    public synchronized void put(K key, V value) {
        map.put(key, new Entry<>(value, System.currentTimeMillis() + ttlMillis));
    }

    public synchronized int size() {
        return map.size();
    }

    /** CK-E4：取走即移除（TtftChannel take 语义承载；additive——既有 get/put/size 消费方零影响）。 */
    public synchronized V remove(K key) {
        Entry<V> e = map.remove(key);
        return e == null ? null : e.value;
    }

    private record Entry<V>(V value, long expireAt) {
    }
}
