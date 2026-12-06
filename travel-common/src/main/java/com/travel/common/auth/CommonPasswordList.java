package com.travel.common.auth;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** CX-A4（S-4）：常见弱口令黑名单单源——classpath {@code auth/common-passwords.txt}
 *  存公开常见弱口令构造清单的 SHA-256 前 16 hex 小写（不含明文）。查询侧同形态哈希比对。 */
public final class CommonPasswordList {

    private static final Set<String> HASHES = load();

    private CommonPasswordList() {
    }

    /** true=命中常见弱口令表。 */
    public static boolean contains(String password) {
        if (password == null || HASHES.isEmpty()) {
            return false;
        }
        return HASHES.contains(sha256Short16(password));
    }

    private static String sha256Short16(String raw) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                hex.append(String.format("%02x", bytes[i]));
            }
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static Set<String> load() {
        Set<String> set = new HashSet<>();
        try (InputStream in = CommonPasswordList.class.getResourceAsStream("/auth/common-passwords.txt")) {
            if (in != null) {
                for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
                    String value = line.trim().toLowerCase(Locale.ROOT);
                    if (!value.isEmpty()) {
                        set.add(value);
                    }
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException("auth/common-passwords.txt load failed", e);
        }
        return set;
    }
}
