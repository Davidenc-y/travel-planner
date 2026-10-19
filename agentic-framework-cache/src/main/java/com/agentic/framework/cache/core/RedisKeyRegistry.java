package com.agentic.framework.cache.core;

import org.springframework.core.env.Environment;

import com.agentic.framework.core.AgenticNamespace;

/**
 * BB-5：Redis 键空间注册表——全仓 Redis 键前缀的唯一权威清单。
 *
 * <p>每条注册包含：前缀模式、owner（键域语义——BU-4 中性化定版：chat/itinerary/map/
 * auth/rag/etl/llm/system，描述键属于什么域而非哪个业务模块）、用途、是否有 TTL、失效方式。
 * 新增 Redis 缓存键时必须在此注册（code review 检查项）。</p>
 *
 * <p>管理方式：AdminCacheController /admin/redis/caches 消费本表，
 * 逐前缀 SCAN 统计键数并展示；/admin/redis/caches/{prefix}/evict 按前缀手动清除。</p>
 */
public final class RedisKeyRegistry {

    private RedisKeyRegistry() {
    }

    /** 注册条目：前缀（支持 glob 通配）、owner（键域语义，BU-4 定版）、用途、TTL 类型、失效方式 */
    public record KeyEntry(String pattern, String owner, String purpose, TtlType ttl, Eviction eviction) {}

    public enum TtlType { NONE, SHORT(60), MEDIUM(600), LONG(3600), DAY(86400), WEEK(604800);
        final int seconds;
        TtlType(int s) { this.seconds = s; }
        TtlType() { this.seconds = 0; }
        public int getSeconds() { return seconds; }
    }

    public enum Eviction { TTL_ONLY, WRITE_EVICT, PUBSUB_INVALIDATE, MANUAL, NATURE_EXPIRE }

    /**
     * BL-3a（E-99）：键域模板占位符——ENTRIES 前缀系条目以 {ns} 起头，消费方经
     * {@link #expand} 按 ns 展开（ns=travel 推导时逐字节等价于原 KEY_PREFIX="travel:" 拼接值）。
     * 原 static 常量 KEY_PREFIX 废止（零外部消费者实测），运行时前缀统一走 ns 派生。
     */
    public static final String NS_PLACEHOLDER = "{ns}";

    /** 模板展开：{ns} → ns（AdminCacheController SCAN/展示与键等价断言唯一通道）。 */
    public static String expand(String pattern, String ns) {
        return pattern.replace(NS_PLACEHOLDER, ns);
    }

    /**
     * ns 解析：读 {@code agentic.namespace}（R8 桥接落盘保证有值；显式设置时即显式值），
     * 规范化失败回落 {@link AgenticNamespace#APP_FALLBACK}（框架语义兜底，非业务字面量）。
     */
    public static String resolveNamespace(Environment env) {
        return AgenticNamespace.resolve(env);
    }

    /** 全仓键前缀注册表（BB 时点快照，新增缓存须追加；owner=键域语义 BU-4 定版——
     * 条目顺序=BL-3a 金样锁序（RedisKeyRegistryKeyEquivalenceTest 索引断言），禁重排） */
    public static final KeyEntry[] ENTRIES = {
        // ==== 键域标注（顺序锁=金样序；owner=chat/itinerary/map/auth/rag/etl/llm/system） ====
        new KeyEntry(NS_PLACEHOLDER + ":cache:stats:*",        "chat",      "看板 stats 聚合结果缓存",      TtlType.SHORT, Eviction.TTL_ONLY),
        new KeyEntry(NS_PLACEHOLDER + ":cache:turnlatency:*",  "chat",      "看板轮次耗时缓存",            TtlType.SHORT, Eviction.TTL_ONLY),
        new KeyEntry(NS_PLACEHOLDER + ":cache:latencyspans:*", "chat",      "看板延迟分段缓存",            TtlType.SHORT, Eviction.TTL_ONLY),
        new KeyEntry(NS_PLACEHOLDER + ":cache:usage:*",        "chat",      "个人中心用量统计缓存",        TtlType.MEDIUM, Eviction.TTL_ONLY),
        new KeyEntry(NS_PLACEHOLDER + ":attr:cities",           "rag",       "城市列表缓存",               TtlType.DAY,   Eviction.WRITE_EVICT),
        new KeyEntry(NS_PLACEHOLDER + ":attr:coords:*",         "rag",       "城市坐标集缓存",             TtlType.DAY,   Eviction.WRITE_EVICT),
        new KeyEntry(NS_PLACEHOLDER + ":chat:sessions:*",       "chat",      "会话列表缓存",               TtlType.SHORT, Eviction.WRITE_EVICT),
        new KeyEntry(NS_PLACEHOLDER + ":itn:detail:*",         "itinerary", "行程详情缓存",               TtlType.MEDIUM, Eviction.WRITE_EVICT),
        new KeyEntry(NS_PLACEHOLDER + ":map:route:v1:*",        "map",       "高德路线缓存",               TtlType.DAY,   Eviction.TTL_ONLY),
        new KeyEntry(NS_PLACEHOLDER + ":map:geocode:v1:*",      "map",       "地理编码缓存",               TtlType.DAY,   Eviction.TTL_ONLY),
        new KeyEntry(NS_PLACEHOLDER + ":map:quota:*",           "map",       "高德地图日/月配额",          TtlType.DAY,   Eviction.NATURE_EXPIRE),
        new KeyEntry(NS_PLACEHOLDER + ":tavily:credits:*",      "rag",       "Tavily 月度信用计数",        TtlType.WEEK,  Eviction.NATURE_EXPIRE),
        new KeyEntry(NS_PLACEHOLDER + ":ai:budget:*",  "llm",       "LLM token 预算计数",         TtlType.DAY,   Eviction.NATURE_EXPIRE),
        new KeyEntry(NS_PLACEHOLDER + ":rag:metrics:*",         "rag",       "RAG 质量日计数",            TtlType.DAY,   Eviction.NATURE_EXPIRE),
        new KeyEntry(NS_PLACEHOLDER + ":chat:interrupt:*", "chat", "聊天中断标记",              TtlType.SHORT, Eviction.NATURE_EXPIRE),
        new KeyEntry(NS_PLACEHOLDER + ":chat:breakpoint:*", "chat", "聊天断点快照",              TtlType.MEDIUM,Eviction.NATURE_EXPIRE),
        new KeyEntry(NS_PLACEHOLDER + ":brief:*",               "chat",      "简报快照",                  TtlType.SHORT, Eviction.NATURE_EXPIRE),
        new KeyEntry(NS_PLACEHOLDER + ":chat:supledger:*", "chat", "supervisor 结果台账",        TtlType.MEDIUM,Eviction.NATURE_EXPIRE),
        new KeyEntry(NS_PLACEHOLDER + ":refresh_token:*", "auth", "刷新令牌",                    TtlType.WEEK,  Eviction.WRITE_EVICT),
        new KeyEntry(NS_PLACEHOLDER + ":jwt:blacklist:*",       "auth",      "JWT 吊销黑名单",             TtlType.DAY,   Eviction.NATURE_EXPIRE),
        new KeyEntry(NS_PLACEHOLDER + ":gray:overrides",        "system",    "灰度开关覆盖层",             TtlType.NONE,  Eviction.MANUAL),
        new KeyEntry(NS_PLACEHOLDER + ":etl:changes",           "etl",       "ETL 变更事件 Stream",        TtlType.NONE,  Eviction.MANUAL),
        new KeyEntry(NS_PLACEHOLDER + ":chat:writeback",        "chat",      "writeback 事件 Stream",      TtlType.NONE,  Eviction.MANUAL),
    };
}
