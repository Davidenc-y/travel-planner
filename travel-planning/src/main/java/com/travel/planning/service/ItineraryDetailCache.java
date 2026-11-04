package com.travel.planning.service;

import com.travel.planning.service.export.ItineraryVersionPortImpl;

import com.agentic.framework.cache.core.TtlJitter;
import com.travel.common.dto.ItineraryResponseDTO;
import com.travel.common.util.JsonUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * HC-3：行程详情读缓存（key = travel:itn:detail:{id}，DTO JSON，TTL 10min）。
 *
 * <p>读路径缓存命中且归属匹配时直接返回（跳过 DB 查询与 DTO 组装）；未命中按原逻辑
 * 组装并回写。写点主动失效挂在 ItineraryController 四个写端点（重命名/约束 PATCH/
 * 版本切换/rollback）；聊天 REFINE 写库（ItineraryVersionPortImpl）不在本步白名单，
 * 由 10min TTL 自然过期兜底（最大陈旧窗口 10 分钟）。
 * 开关 {@code perf.itinerary-cache.enabled}（默认 true=唯一开关；CK-B7b：灰度第二道门
 * {@code gray.itinerary-detail-cache.enabled} 毕业——三点门控/GRAY_KEY/KNOWN_KEYS 登记/
 * committed 载体四点全删，零新键）；停用或 Redis 异常一律降级为
 * 原库读路径，缓存通道不阻断主流程。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@Component
public class ItineraryDetailCache {

    /** 缓存键前缀（拼 itinerary id） */
    public static final String KEY_PREFIX = "travel:itn:detail:";
    /** TTL：10 分钟基准（BB-4：put 时经 TtlJitter 加 [0, +20%] 抖动，防同批过期雪崩） */
    private static final Duration TTL = Duration.ofMinutes(10);
    /** BB-4：空值标记（穿透防护；与 RedisResultCache.EMPTY_MARKER 字面一致——冻结骨架常量为
     * private，最小耦合取本地字面常量，禁改冻结类） */
    static final String EMPTY_MARKER = "{EMPTY}";
    /** BB-4：空值缓存窗口（穿透防护短 TTL） */
    private static final Duration EMPTY_TTL = Duration.ofSeconds(60);

    private final StringRedisTemplate redisTemplate;
    /** CK-E2：TtlJitter 实例注入（原静态调用点）——ObjectProvider 承载 agentic.cache 条件装配
     *  （键关=TtlJitter bean 缺省），fallback 默认 20%（=原静态面默认；yml 全仓零覆盖实证=行为等价）。
     *  测试直构传 null provider 同效 fallback。 */
    private final ObjectProvider<TtlJitter> ttlJitterProvider;

    /** 开关（默认 true；Spring 环境由 perf.itinerary-cache.enabled 覆盖，未配置时注入 ":true" 缺省；
     *  CK-B7b：唯一开关——灰度第二道门已毕业删除）。 */
    @Value("${perf.itinerary-cache.enabled:true}")
    private boolean enabled = true;

    public ItineraryDetailCache(StringRedisTemplate redisTemplate, ObjectProvider<TtlJitter> ttlJitterProvider) {
        this.redisTemplate = redisTemplate;
        this.ttlJitterProvider = ttlJitterProvider;
    }

    private TtlJitter ttlJitter() {
        TtlJitter j = ttlJitterProvider == null ? null : ttlJitterProvider.getIfAvailable();
        return j != null ? j : new TtlJitter(20);
    }

    /** 缓存读取：未命中/停用/异常返回 null（调用方降级为原库读路径）；
     * BB-4：返回 dto==null 的 CachedDetail = 空值缓存命中（该 ID 确认不存在，60s 窗口），调用方应跳过 DB */
    public CachedDetail get(Long id) {
        if (!enabled) {
            return null;
        }
        try {
            String json = redisTemplate.opsForValue().get(KEY_PREFIX + id);
            if (json == null) {
                return null;
            }
            if (EMPTY_MARKER.equals(json)) {
                log.debug("[ItineraryDetailCache] 空值缓存命中: id={}", id);
                return new CachedDetail(null, null);
            }
            Envelope envelope = JsonUtils.fromJson(json, Envelope.class);
            if (envelope == null || envelope.dto == null) {
                return null;
            }
            log.debug("[ItineraryDetailCache] 命中: id={}", id);
            return new CachedDetail(envelope.ownerId, envelope.dto);
        } catch (Exception e) {
            log.warn("[ItineraryDetailCache] 读取失败（降级原库读）: id={}, error={}", id, e.getMessage());
            return null;
        }
    }

    /** 缓存回写（DTO JSON + ownerId 封装，TTL 10min 基准+抖动；失败仅 WARN 不阻断主路径） */
    public void put(Long id, ItineraryResponseDTO dto, Long ownerId) {
        if (!enabled) {
            return;
        }
        try {
            redisTemplate.opsForValue().set(KEY_PREFIX + id,
                    JsonUtils.toJson(new Envelope(ownerId, dto)), ttlJitter().jitter(TTL));
        } catch (Exception e) {
            log.warn("[ItineraryDetailCache] 回写失败（不阻断主路径）: id={}, error={}", id, e.getMessage());
        }
    }

    /** BB-4：空值缓存登记（DB 查不到时由读路径调用）——60s 窗口内同 ID 重复请求跳过 DB（穿透防护）。 */
    public void putEmpty(Long id) {
        if (!enabled) {
            return;
        }
        try {
            redisTemplate.opsForValue().set(KEY_PREFIX + id, EMPTY_MARKER, EMPTY_TTL);
        } catch (Exception e) {
            log.warn("[ItineraryDetailCache] 空值登记失败（不阻断主路径）: id={}, error={}", id, e.getMessage());
        }
    }

    /** 主动失效（写点调用：重命名/约束 PATCH/版本切换/rollback；失败回落 TTL 自然过期） */
    public void evict(Long id) {
        if (!enabled) {
            return;
        }
        try {
            redisTemplate.delete(KEY_PREFIX + id);
            log.info("[ItineraryDetailCache] 已失效: id={}", id);
        } catch (Exception e) {
            log.warn("[ItineraryDetailCache] 失效失败（TTL 自然过期兜底）: id={}, error={}", id, e.getMessage());
        }
    }

    /** 缓存命中结果（ownerId 供命中侧归属快速核对；dto 为缓存体；BB-4：dto==null=空值缓存命中） */
    public record CachedDetail(Long ownerId, ItineraryResponseDTO dto) {
    }

    /** JSON 封装（public 字段供 Jackson；无 final 以保持可反序列化） */
    private static class Envelope {
        public Long ownerId;
        public ItineraryResponseDTO dto;

        public Envelope() {
        }

        Envelope(Long ownerId, ItineraryResponseDTO dto) {
            this.ownerId = ownerId;
            this.dto = dto;
        }
    }
}
