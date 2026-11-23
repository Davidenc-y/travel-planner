package com.agentic.framework.cache.core;

import org.springframework.core.env.Environment;

import com.agentic.framework.core.AgenticNamespace;

/**
 * BB-5：Redis 键空间注册表——全仓 Redis 键前缀的唯一权威清单。
 *
 * <p>每条注册包含：前缀模式、owner（键域语义——BU-4 中性化定版：session/artifact/
 * auth/rag/etl/llm/system 及宿主扩展域，描述键属于什么域而非哪个业务模块）、用途、是否有 TTL、失效方式。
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
     * {@link #expand} 按 ns 展开（ns 派生展开；缺省 ns 字节等价性凭证由 Nacos 快照与 NamespaceBridge 退役规程承载）。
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

    /** 框架自构键段（BW-12③+CP-D2：业务键志与 rag 域 tavily:credits 已外移 KeyCatalogContributor
     *  派生——BusinessRedisKeyCatalog 自 rag properties credits-key-prefix 派生（空={ns} 回退）；
     *  框架段仅留自构一条。条目顺序=框架段金样锁序（等价测试 pin），禁重排 */
    public static final KeyEntry[] ENTRIES = {
        // ==== 框架自构键段（BW-12③+CP-D2：业务 21 条+tavily:credits 均外移 KeyCatalogContributor；
        // 顺序=框架段金样序 pin（ai:budget=0），禁重排） ====
        new KeyEntry(NS_PLACEHOLDER + ":ai:budget:*",  "llm",       "LLM token 预算计数",         TtlType.DAY,   Eviction.NATURE_EXPIRE),
    };

    /** BW-12①：合并视图——框架段（ENTRIES 原序）+贡献段（KeyCatalogContributor 按 @Order 收集序）。
     *  跨进程断言面：planning 上下文 mergedEntries 全集 == 原金样 23 条 set（CP-D2 后 tavily:credits
     *  自贡献段派生，set 等价保持；序=tavily 移贡献段尾）。 */
    public static KeyEntry[] mergedEntries(java.util.List<KeyEntry> contributed) {
        if (contributed == null || contributed.isEmpty()) {
            return ENTRIES;
        }
        KeyEntry[] out = new KeyEntry[ENTRIES.length + contributed.size()];
        System.arraycopy(ENTRIES, 0, out, 0, ENTRIES.length);
        for (int i = 0; i < contributed.size(); i++) {
            out[ENTRIES.length + i] = contributed.get(i);
        }
        return out;
    }
}
