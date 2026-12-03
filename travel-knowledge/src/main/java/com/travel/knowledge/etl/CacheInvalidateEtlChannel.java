package com.travel.knowledge.etl;

import com.agentic.framework.etl.core.ChangeBatch;
import com.agentic.framework.etl.core.ChannelResult;
import com.agentic.framework.etl.core.EtlChannel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * BF-7a：缓存失效通道（EtlChannel SPI 第二生产实现，E-67；order=10 后置于索引通道——
 * 方案 order() javadoc「先索引后缓存失效」的字面落地）。
 *
 * <p>失效范围=RedisKeyRegistry 登记 WRITE_EVICT 语义的单键 {@code travel:attr:cities}
 * （景点集合变更后城市列表应刷新）；通配键（travel:attr:coords:*）留待需要时扩通道。
 * <b>自愈 fail-open 契约</b>：失效失败恒返回 success=true（缓存陈旧可由 TTL 自愈，
 * 不得阻断索引通道的 ACK 主链路）；键集见 RedisKeyRegistry（BB-5）。</p>
 *
 * @author david_ency
 * @since BF-7a
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CacheInvalidateEtlChannel implements EtlChannel {

    private final StringRedisTemplate redisTemplate;
    private final org.springframework.core.env.Environment environment;

    /** CW 审计修复（CW-E3 遗漏接线）：ETL 失效通道同步触发 PoiCityIndex 重建（optional 保持单测 2 参构造兼容）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.travel.knowledge.rag.support.PoiCityIndex poiCityIndex;

    /** BL-3c（R3）：ns 派生 cities 键。 */
    private String citiesKey() {
        return com.agentic.framework.cache.core.RedisKeyRegistry.resolveNamespace(environment) + ":attr:cities";
    }

    @Override
    public String name() {
        return "cache-invalidate";
    }

    /** order=10：索引通道（默认 0）之后执行。 */
    @Override
    public int order() {
        return 10;
    }

    @Override
    public ChannelResult apply(ChangeBatch batch) {
        try {
            redisTemplate.delete(citiesKey());
            // CM-C1：补发同款失效广播——非 EtlController 入口（outbox 驱动/重试路径）的
            // ETL 完成同样驱动全实例清缓存（chat-domain CityCorpusCache + knowledge
            // QueryTtlCache invalidateAll）。fail-open 契约不变：广播失败仅 WARN 不阻断。
            try {
                String channel = com.agentic.framework.etl.core.CacheInvalidationContract
                        .channelFor(com.agentic.framework.cache.core.RedisKeyRegistry
                                .resolveNamespace(environment));
                redisTemplate.convertAndSend(channel,
                        com.travel.common.constant.CacheInvalidationContracts.PAYLOAD_CITY_COUNTS);
                log.info("[CacheInvalidateEtlChannel] 失效广播已发布: channel={}", channel);
            } catch (Exception broadcastErr) {
                log.warn("[CacheInvalidateEtlChannel] 失效广播发布失败（fail-open，缓存按 TTL 过期）: {}",
                        broadcastErr.getMessage());
            }
            if (poiCityIndex != null) {
                poiCityIndex.rebuild(); // fail-open 内置在 rebuild() 内部
            }
            return new ChannelResult(true, 1, "evicted " + citiesKey());
        } catch (Exception e) {
            log.warn("[CacheInvalidateEtlChannel] 缓存失效失败（fail-open 不阻断主链路）: err={}", e.getMessage());
            return new ChannelResult(true, 0, "evict-fail-open: " + e.getMessage());
        }
    }
}
