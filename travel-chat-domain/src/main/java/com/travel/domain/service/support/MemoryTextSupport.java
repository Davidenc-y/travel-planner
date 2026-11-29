package com.travel.domain.service.support;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * CV-H6⑥：memory 面同体 util 收敛——sha256（会话切片 hash 双副本收敛）与
 * sanitize 委托形态（Port 缺失 WARN 声明面由调用方承载，本 util 只收纯函数面）。
 */
public final class MemoryTextSupport {

    private MemoryTextSupport() {
    }

    /** SHA-256 十六进制全文（调用方按需截 12 位）。 */
    public static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : bytes) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用（JVM 基线面）", e);
        }
    }
}
