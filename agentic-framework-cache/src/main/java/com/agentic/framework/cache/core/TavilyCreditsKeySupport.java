package com.agentic.framework.cache.core;

import org.springframework.core.env.Environment;

/**
 * Tavily 月度信用计数键的目录条目派生（厂商边界文件——CX 审计 2026-12-06）。
 *
 * <p>CP-D2 起该目录条目由宿主贡献段追加段尾，派生所需的框架键名一直留在宿主业务码里
 * （Environment 直读；E-145 扫描只认 @Value，故未拦）。键面属框架，收敛到本处；
 * 宿主经 {@link #entry} 取条目，不在业务码里直写 agentic.* 键。厂商令牌只在本文件出现
 * （FrameworkNeutralityInvariantTest R6 边界面；键目录本体保持中立）。</p>
 */
public final class TavilyCreditsKeySupport {

    private TavilyCreditsKeySupport() {
    }

    /** 配置了绝对前缀（{@code agentic.rag.tavily.credits-key-prefix}）→ pattern=prefix+"*"；
     *  空/缺省/env 为 null → {ns} 回退。条目五参与 CP-D2 前的框架段条目逐字节等价。 */
    public static RedisKeyRegistry.KeyEntry entry(Environment env) {
        String prefix = env == null ? null : env.getProperty("agentic.rag.tavily.credits-key-prefix");
        String pattern = (prefix == null || prefix.isBlank())
                ? RedisKeyRegistry.NS_PLACEHOLDER + ":tavily:credits:*" : prefix + "*";
        return new RedisKeyRegistry.KeyEntry(pattern, "rag", "Tavily 月度信用计数",
                RedisKeyRegistry.TtlType.WEEK, RedisKeyRegistry.Eviction.NATURE_EXPIRE);
    }
}
