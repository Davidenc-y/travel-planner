package com.travel.planning.config;

import com.agentic.framework.cache.core.KeyCatalogContributor;
import com.agentic.framework.cache.core.RedisKeyRegistry.KeyEntry;
import com.agentic.framework.cache.core.RedisKeyRegistry.TtlType;
import com.agentic.framework.cache.core.RedisKeyRegistry.Eviction;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * BW-12②：业务键志单一贡献类（原 RedisKeyRegistry.ENTRIES 21 条业务自构条目五参逐字外移；
 * 框架段仅留 ai:budget/tavily:credits 两条框架自构）。
 *
 * <p>驻留 planning 正确形态（v1.5 定版）：目录唯一消费方 AdminCacheController 跑在 planning
 * 进程，贡献 bean 在消费进程可见即满足合并视图。按域分组（组序=原金样序抽去框架自构两条；
 * 组内序不变）：</p>
 *
 * <p>域归属（E-110 中性键域语义）：chat/itinerary/map/auth/rag/etl/system——
 * auth/etl/rag 域条目由宿主 planning 代注册（auth 属 common、etl/rag 属 knowledge，
 * 属主模块 bean 在 planning 进程不可见或引入依赖边界破坏 crawl 隔离，v1.5 实证）。</p>
 */
// @Component 装配：KeyCatalogContributor 贡献段（FrameworkCacheAutoConfiguration @Order 收集）
@Component
public class BusinessRedisKeyCatalog implements KeyCatalogContributor {

    /** 贡献段金样序（21 条=原 ENTRIES 序抽去框架两条后逐字一致，禁重排；域注释仅标注属主，不改序） */
    private static final List<KeyEntry> ENTRIES = List.of(
        new KeyEntry("{ns}:cache:stats:*",        "chat",      "看板 stats 聚合结果缓存",      TtlType.SHORT, Eviction.TTL_ONLY),
        new KeyEntry("{ns}:cache:turnlatency:*",  "chat",      "看板轮次耗时缓存",            TtlType.SHORT, Eviction.TTL_ONLY),
        new KeyEntry("{ns}:cache:latencyspans:*", "chat",      "看板延迟分段缓存",            TtlType.SHORT, Eviction.TTL_ONLY),
        new KeyEntry("{ns}:cache:usage:*",        "chat",      "个人中心用量统计缓存",        TtlType.MEDIUM, Eviction.TTL_ONLY),
        new KeyEntry("{ns}:attr:cities",           "rag",       "城市列表缓存",               TtlType.DAY,   Eviction.WRITE_EVICT),
        new KeyEntry("{ns}:attr:coords:*",         "rag",       "城市坐标集缓存",             TtlType.DAY,   Eviction.WRITE_EVICT),
        new KeyEntry("{ns}:chat:sessions:*",      "chat",      "会话列表缓存",               TtlType.SHORT, Eviction.WRITE_EVICT),
        new KeyEntry("{ns}:itn:detail:*",         "itinerary", "行程详情缓存",               TtlType.MEDIUM, Eviction.WRITE_EVICT),
        new KeyEntry("{ns}:map:route:v1:*",        "map",       "高德路线缓存",               TtlType.DAY,   Eviction.TTL_ONLY),
        new KeyEntry("{ns}:map:geocode:v1:*",      "map",       "地理编码缓存",               TtlType.DAY,   Eviction.TTL_ONLY),
        new KeyEntry("{ns}:map:quota:*",           "map",       "高德地图日/月配额",          TtlType.DAY,   Eviction.NATURE_EXPIRE),
        new KeyEntry("{ns}:rag:metrics:*",         "rag",       "RAG 质量日计数",            TtlType.DAY,   Eviction.NATURE_EXPIRE),
        new KeyEntry("{ns}:chat:interrupt:*",     "chat",      "聊天中断标记",              TtlType.SHORT, Eviction.NATURE_EXPIRE),
        new KeyEntry("{ns}:chat:breakpoint:*",    "chat",      "聊天断点快照",              TtlType.MEDIUM,Eviction.NATURE_EXPIRE),
        new KeyEntry("{ns}:brief:*",              "chat",      "简报快照",                  TtlType.SHORT, Eviction.NATURE_EXPIRE),
        new KeyEntry("{ns}:chat:supledger:*",     "chat",      "supervisor 结果台账",        TtlType.MEDIUM,Eviction.NATURE_EXPIRE),
        new KeyEntry("{ns}:refresh_token:*",       "auth",      "刷新令牌",                    TtlType.WEEK,  Eviction.WRITE_EVICT),
        new KeyEntry("{ns}:jwt:blacklist:*",       "auth",      "JWT 吊销黑名单",             TtlType.DAY,   Eviction.NATURE_EXPIRE),
        new KeyEntry("{ns}:gray:overrides",        "system",    "灰度开关覆盖层",             TtlType.NONE,  Eviction.MANUAL),
        new KeyEntry("{ns}:etl:changes",           "etl",       "ETL 变更事件 Stream",        TtlType.NONE,  Eviction.MANUAL),
        new KeyEntry("{ns}:eventbus:writeback",       "eventbus", "writeback 事件 Stream（CJ-C1 中立化，原 chat 域）", TtlType.NONE,  Eviction.MANUAL),
        new KeyEntry("{ns}:eventbus:writeback:dlq",   "eventbus", "writeback 死信 Stream（CA-4c/R3-3 金序紧随主流键；CJ-C1 随主流键）", TtlType.NONE, Eviction.MANUAL),
        new KeyEntry("{ns}:eventbus:writeback:consumed:*", "eventbus", "writeback 幂等去重 SETNX（24h TTL，CA-4c④；CJ-C1 随主流键）", TtlType.DAY, Eviction.NATURE_EXPIRE));

    @Override
    public List<KeyEntry> keyEntries() {
        return ENTRIES;
    }
}
