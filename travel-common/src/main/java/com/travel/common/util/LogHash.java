package com.travel.common.util;

/**
 * CX-B6（S-15）：用户原文日志收敛单源——len + SHA-256 前 12 hex（原文不出日志；
 * 日志级别与语句其余部分由调用点保持不变）。
 *
 * <p>审计修正（2026-12-06）：实现下沉到框架
 * {@link com.agentic.framework.core.util.LogHash}（框架模块原先无法引用本类，McpWebSearchAdapter
 * 四处检索词/结果标题原文日志因此未收敛）；本类保留为业务侧入口，委托同源实现。</p>
 */
public final class LogHash {

    private LogHash() {
    }

    /** 形如 {@code len=12,hash=1a2b3c4d5e6f}；null → {@code len=0,hash=null}。 */
    public static String of(String raw) {
        return com.agentic.framework.core.util.LogHash.of(raw);
    }

    /** SHA-256 全量 hex（64 位小写）；null → null。 */
    public static String sha256Hex(String raw) {
        return com.agentic.framework.core.util.LogHash.sha256Hex(raw);
    }
}
