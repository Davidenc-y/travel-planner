package com.travel.common.constant;

/**
 * CM-E5（FV-5）：city-counts 缓存失效广播 payload 契约（AP-5 跨任务契约随迁面）。
 *
 * <p>契约单源=docs/zcode/20261002_review/01-AP系列调度短路短路定位与Tavily配额补齐实施方案.md §〇
 * （P0㉖ 契约冻结：payload 逐字，禁自创字段）。原声明面=框架 etl
 * {@code CacheInvalidationContract.PAYLOAD_CITY_COUNTS}（业务 payload 驻框架=FV-5 违规面）——
 * 本类承载业务迁移面；CHANNEL 后缀 {@code cache:invalidate}（中立）留框架原类。
 * 消费者全集=EtlController[knowledge 发布]+CacheInvalidateEtlChannel+chat-domain
 * CityCorpusInvalidation 族+knowledge QueryCacheInvalidation 族（CM-C1 新增）。</p>
 */
public final class CacheInvalidationContracts {

    /** 失效广播 payload（单行 JSON，逐字冻结，禁自创字段；AP-5 契约随迁）。 */
    public static final String PAYLOAD_CITY_COUNTS = "{\"type\":\"cityCounts\"}";

    private CacheInvalidationContracts() {
    }
}
