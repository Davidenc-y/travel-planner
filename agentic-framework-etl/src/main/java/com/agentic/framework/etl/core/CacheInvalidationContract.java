package com.agentic.framework.etl.core;

/**
 * AP-5 跨任务契约常量（甲侧声明）：city-counts 缓存失效广播。
 *
 * <p>契约单源=docs/zcode/20261002_review/01-AP系列调度短路定位与Tavily配额补齐实施方案.md §〇
 * （P0㉖ 契约冻结：频道与 payload 逐字，禁自创字段）；乙侧 planning AP-B2 独立声明同契约，
 * 审计窗合线实测（导入→即时失效→翻转）。CM-E5：payload 常量迁
 * com.宿主侧旧键（业务面），频道后缀留本类。</p>
 */
public final class CacheInvalidationContract {

    /** 失效广播频道 ns 后段（逐字冻结；BL-3b ns 派生单源段） */
    public static final String CHANNEL_CITY_COUNTS_SUFFIX = "cache:invalidate";

    /**
     * BM-1a（E-100 收口）：ns 派生频道（R9 双端同源唯一调用点）；ns=travel 时逐字节等价
     * BL-3a 前字面量 {@code travel:cache:invalidate}（等价锚现居
     * CacheInvalidationContractChannelEquivalenceTest，src/main 字面量零残留）。
     */
    public static String channelCityCounts(String ns) {
        return ns + ":" + CHANNEL_CITY_COUNTS_SUFFIX;
    }

    // CM-E5（FV-5）：PAYLOAD_CITY_COUNTS 已迁 travel-common
    // com.宿主侧旧键（业务 payload 出框架=中立化面；
    // CHANNEL 后缀 cache:invalidate 中立留本类）。

    private CacheInvalidationContract() {
    }
}
