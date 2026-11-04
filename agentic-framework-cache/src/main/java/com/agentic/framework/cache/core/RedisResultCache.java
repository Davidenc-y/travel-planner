package com.agentic.framework.cache.core;

import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.function.Supplier;

/**
 * BB-4：通用 Redis 查询结果缓存（StringRedisTemplate + JSON 序列化）。
 *
 * <p>设计要点：
 * <ul>
 *   <li><b>fail-open</b>：Redis 异常（get/put 均含）→ 降级直查 supplier（P0-BB⑴）；</li>
 *   <li><b>TTL 随机化</b>：put 时经 TtlJitter 实例加 [0, +percent%] 抖动（P0-BB⑵；
 *       CK-E2 实例化——默认构造 20%，bean 注入通道随 yml agentic.cache.ttl-jitter-percent）；</li>
 *   <li><b>空值缓存</b>：supplier 返回 null → 存空标记 "{EMPTY}"（短 TTL 60s），下次命中跳过 DB（P0-BB⑶）；</li>
 *   <li><b>线程安全</b>：无进程内状态，全部操作委托 StringRedisTemplate；多实例安全（Redis 为共享层）。</li>
 * </ul>
 *
 * <p>注意：不做互斥重建（击穿防护）——当前量级（看板单管理员 + 城市列表日变）不值得引入
 * 分布式锁复杂度；如未来高并发场景需要，在此类内加 SETNX singleflight 即可（接口不变）。</p>
 */
@Slf4j
public class RedisResultCache {

    private static final String EMPTY_MARKER = "{EMPTY}";
    private static final Duration EMPTY_TTL = Duration.ofSeconds(60);
    /** CI-D3：私有 mapper 收敛 JsonOps 单源（原 BB 直修的 JavaTimeModule 由 JsonOps 同构承载）。
     * 配置差异披露：JsonOps 另禁 WRITE_DATES_AS_TIMESTAMPS（日期 ISO 字符串非数组）+关
     * FAIL_ON_UNKNOWN_PROPERTIES——读写同走新单源 round-trip 不变，序列化字节变化属语义保持面
     * （R3 判例：round-trip 断言禁字节断言）。E-86 豁免注记随私有副本退役。 */

    private final StringRedisTemplate redis;
    private final String keyPrefix;
    /** CK-E2：TtlJitter 实例化迁移（原静态 TtlJitter.jitter 调用点）——两参构造委托
     *  默认 20%（=原静态面 legacyPercent 默认，yml 全仓零 ttl-jitter 覆盖实证=行为等价），
     *  七个既有构造站点零改；新构造通道（3 参）供 bean 化注入迁移。 */
    private final TtlJitter ttlJitter;

    public RedisResultCache(StringRedisTemplate redis, String keyPrefix) {
        this(redis, keyPrefix, new TtlJitter(20));
    }

    public RedisResultCache(StringRedisTemplate redis, String keyPrefix, TtlJitter ttlJitter) {
        this.redis = redis;
        this.keyPrefix = keyPrefix;
        this.ttlJitter = ttlJitter;
    }

    /** 读取缓存——命中返回反序列化值（含空标记→null），miss 或异常返回 null（调用方自行直查）。 */
    public <T> T get(String key, Class<T> type) {
        return getRaw(key, type).valueOrElse(null);
    }

    /** 写入缓存——TTL 经 TtlJitter 随机化；null 值存空标记（P0-BB⑶）。 */
    public <T> void put(String key, T value, Duration baseTtl) {
        try {
            String fullKey = keyPrefix + key;
            Duration ttl = ttlJitter.jitter(baseTtl);
            if (value == null) {
                redis.opsForValue().set(fullKey, EMPTY_MARKER, EMPTY_TTL);
            } else {
                redis.opsForValue().set(fullKey, com.agentic.framework.core.util.JsonOps.toJson(value), ttl);
            }
        } catch (Exception e) {
            log.debug("[RedisResultCache] put 降级跳过: key={}, err={}", keyPrefix + key, e.getMessage());
        }
    }

    /** 组合读：缓存命中直接返回，miss→supplier 直查→写缓存→返回值。 */
    public <T> T computeIfAbsent(String key, Class<T> type, Duration ttl, Supplier<T> supplier) {
        // BW-5⑤：单读收敛（原 get+isCachedEmpty 两次 GET；v1.7 实证每次 miss 必双读）
        RawEntry<T> entry = getRaw(key, type);
        if (entry.hit()) {
            return entry.valueOrElse(null);
        }
        T value = supplier.get();
        put(key, value, ttl);
        return value;
    }

    /** 检查是否命中空标记（防穿透第二次查询跳过 DB）。 */
    public boolean isCachedEmpty(String key) {
        return getRaw(key, Object.class).emptyMarker();
    }

    /** BW-5⑤：单次读三态（缺键/空标记/值）——get/isCachedEmpty/computeIfAbsent 共用读点。 */
    private <T> RawEntry<T> getRaw(String key, Class<T> type) {
        try {
            String json = redis.opsForValue().get(keyPrefix + key);
            if (json == null) {
                return RawEntry.miss();
            }
            if (EMPTY_MARKER.equals(json)) {
                return RawEntry.empty();
            }
            return RawEntry.value(com.agentic.framework.core.util.JsonOps.fromJson(json, type));
        } catch (Exception e) {
            log.debug("[RedisResultCache] get 降级直查: key={}, err={}", keyPrefix + key, e.getMessage());
            return RawEntry.miss();
        }
    }

    /** BW-5⑤：读结果三态载体（hit=值或空标记命中；emptyMarker=空标记；value=反序列化值）。 */
    private record RawEntry<T>(boolean present, boolean emptyMarker, T value) {

        static <T> RawEntry<T> miss() {
            return new RawEntry<>(false, false, null);
        }

        static <T> RawEntry<T> empty() {
            return new RawEntry<>(true, true, null);
        }

        static <T> RawEntry<T> value(T v) {
            return new RawEntry<>(true, false, v);
        }

        boolean hit() {
            return present;
        }

        T valueOrElse(T fallback) {
            return present && !emptyMarker ? value : fallback;
        }
    }

    /** 主动失效（写→删缓存链）。 */
    public void evict(String key) {
        try {
            redis.delete(keyPrefix + key);
        } catch (Exception e) {
            log.debug("[RedisResultCache] evict 降级跳过: key={}, err={}", keyPrefix + key, e.getMessage());
        }
    }
}
