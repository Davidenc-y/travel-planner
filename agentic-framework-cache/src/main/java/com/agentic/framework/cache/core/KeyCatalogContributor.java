package com.agentic.framework.cache.core;

import java.util.List;

/**
 * BW-12①：业务键目录贡献端口（RedisKeyRegistry 业务键志外移承载面）。
 *
 * <p>业务侧向合并视图贡献自有键志；框架仅聚合渲染（E-110）。
 * 实现方按域分组返回条目；框架经 ObjectProvider 按 @Order 收集，
 * 追加于框架段（ENTRIES）之后（框架段原序+贡献段=金样合并序）。</p>
 */
public interface KeyCatalogContributor {

    /** 贡献条目（五参与 RedisKeyRegistry.KeyEntry 逐字同源；顺序=贡献段金样序，禁重排）。 */
    List<RedisKeyRegistry.KeyEntry> keyEntries();
}
