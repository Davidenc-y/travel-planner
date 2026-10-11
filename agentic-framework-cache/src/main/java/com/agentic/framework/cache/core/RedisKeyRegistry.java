package com.agentic.framework.cache.core;

/**
 * BB-5：Redis 键空间注册表——全仓 Redis 键前缀的唯一权威清单。
 *
 * <p>每条注册包含：前缀模式、所属模块、用途、是否有 TTL、失效方式。
 * 新增 Redis 缓存键时必须在此注册（code review 检查项）。</p>
 *
 * <p>管理方式：AdminCacheController /admin/redis/caches 消费本表，
 * 逐前缀 SCAN 统计键数并展示；/admin/redis/caches/{prefix}/evict 按前缀手动清除。</p>
 */
public final class RedisKeyRegistry {

    private RedisKeyRegistry() {
    }

    /** 注册条目：前缀（支持 glob 通配）、模块、用途、TTL 类型、失效方式 */
    public record KeyEntry(String pattern, String module, String purpose, TtlType ttl, Eviction eviction) {}

    public enum TtlType { NONE, SHORT(60), MEDIUM(600), LONG(3600), DAY(86400), WEEK(604800);
        final int seconds;
        TtlType(int s) { this.seconds = s; }
        TtlType() { this.seconds = 0; }
        public int getSeconds() { return seconds; }
    }

    public enum Eviction { TTL_ONLY, WRITE_EVICT, PUBSUB_INVALIDATE, MANUAL, NATURE_EXPIRE }

    /**
     * 键前缀集中种子（BK-11/R4/R12：travel:* 种子前缀单点化，缺省=现值——缓存键连续性
     * 零风险：static final 编译期常量折叠，ENTRIES 逐字节同；运行时写键点前缀统一=
     * 独立工程留审计窗评审）。
     */
    public static final String KEY_PREFIX = "travel:";

    /** 全仓键前缀注册表（BB 时点快照，新增缓存须追加） */
    public static final KeyEntry[] ENTRIES = {
        // ==== 缓存类（BB 新增/增强） ====
        new KeyEntry(KEY_PREFIX + "cache:stats:*",        "planning",  "看板 stats 聚合结果缓存",      TtlType.SHORT, Eviction.TTL_ONLY),
        new KeyEntry(KEY_PREFIX + "cache:turnlatency:*",  "planning",  "看板轮次耗时缓存",            TtlType.SHORT, Eviction.TTL_ONLY),
        new KeyEntry(KEY_PREFIX + "cache:latencyspans:*", "planning",  "看板延迟分段缓存",            TtlType.SHORT, Eviction.TTL_ONLY),
        new KeyEntry(KEY_PREFIX + "cache:usage:*",        "planning",  "个人中心用量统计缓存",        TtlType.MEDIUM, Eviction.TTL_ONLY),
        new KeyEntry(KEY_PREFIX + "attr:cities",           "knowledge", "城市列表缓存",               TtlType.DAY,   Eviction.WRITE_EVICT),
        new KeyEntry(KEY_PREFIX + "attr:coords:*",         "knowledge", "城市坐标集缓存",             TtlType.DAY,   Eviction.WRITE_EVICT),
        new KeyEntry(KEY_PREFIX + "chat:sessions:*",       "planning",  "会话列表缓存",               TtlType.SHORT, Eviction.WRITE_EVICT),
        // ==== 既有缓存（登记不动） ====
        new KeyEntry(KEY_PREFIX + "itn:detail:*",         "planning",  "行程详情缓存",               TtlType.MEDIUM, Eviction.WRITE_EVICT),
        new KeyEntry(KEY_PREFIX + "map:route:v1:*",        "planning",  "高德路线缓存",               TtlType.DAY,   Eviction.TTL_ONLY),
        new KeyEntry(KEY_PREFIX + "map:geocode:v1:*",      "planning",  "地理编码缓存",               TtlType.DAY,   Eviction.TTL_ONLY),
        // ==== 计数器/配额（fail-closed 语义） ====
        new KeyEntry(KEY_PREFIX + "map:quota:*",           "planning",  "高德地图日/月配额",          TtlType.DAY,   Eviction.NATURE_EXPIRE),
        new KeyEntry(KEY_PREFIX + "tavily:credits:*",      "knowledge", "Tavily 月度信用计数",        TtlType.WEEK,  Eviction.NATURE_EXPIRE),
        new KeyEntry("ai:budget:*",                   "ai-gateway","LLM token 预算计数",         TtlType.DAY,   Eviction.NATURE_EXPIRE),
        new KeyEntry(KEY_PREFIX + "rag:metrics:*",         "chat-domain","RAG 质量日计数",            TtlType.DAY,   Eviction.NATURE_EXPIRE),
        // ==== 会话/状态存储 ====
        new KeyEntry("chat:interrupt:*",             "chat-domain","聊天中断标记",              TtlType.SHORT, Eviction.NATURE_EXPIRE),
        new KeyEntry("chat:breakpoint:*",            "chat-domain","聊天断点快照",              TtlType.MEDIUM,Eviction.NATURE_EXPIRE),
        new KeyEntry(KEY_PREFIX + "brief:*",               "chat-domain","简报快照",                  TtlType.SHORT, Eviction.NATURE_EXPIRE),
        new KeyEntry("chat:supledger:*",             "chat-domain","supervisor 结果台账",        TtlType.MEDIUM,Eviction.NATURE_EXPIRE),
        new KeyEntry("refresh_token:*",              "planning",  "刷新令牌",                    TtlType.WEEK,  Eviction.WRITE_EVICT),
        new KeyEntry(KEY_PREFIX + "jwt:blacklist:*",       "planning",  "JWT 吊销黑名单",             TtlType.DAY,   Eviction.NATURE_EXPIRE),
        new KeyEntry(KEY_PREFIX + "gray:overrides",        "common",    "灰度开关覆盖层",             TtlType.NONE,  Eviction.MANUAL),
        // ==== Stream 队列（无 TTL，受 allkeys-lru 驱逐风险） ====
        new KeyEntry(KEY_PREFIX + "etl:changes",           "knowledge", "ETL 变更事件 Stream",        TtlType.NONE,  Eviction.MANUAL),
        new KeyEntry(KEY_PREFIX + "chat:writeback",        "planning",  "writeback 事件 Stream",      TtlType.NONE,  Eviction.MANUAL),
    };
}
