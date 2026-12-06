package com.agentic.framework.core.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 日志摘要单源（框架侧）：len + SHA-256 前 12 hex——原文不进日志。
 * 框架各模块的"用户原文类"日志（检索词、外部结果标题等）统一经此输出；业务侧同名工具委托到本类。
 */
public final class LogHash {

    private LogHash() {
    }

    /** 形如 {@code len=12,hash=1a2b3c4d5e6f}；null → {@code len=0,hash=null}。 */
    public static String of(String raw) {
        if (raw == null) {
            return "len=0,hash=null";
        }
        String full = sha256Hex(raw);
        return "len=" + raw.length() + ",hash=" + (full == null ? "unavailable" : full.substring(0, 12));
    }

    /** SHA-256 全量 hex（64 位小写）；null → null。摘要器不可用时返回 null（JCA 必备算法，实际不可达）。 */
    public static String sha256Hex(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            return null;
        }
    }
}
