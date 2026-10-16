package com.agentic.framework.core;

import java.util.Locale;

/**
 * E-96 命名空间契约（BL-1a）：框架键域命名空间的单一推导入口。
 *
 * <p>三态优先级=显式 {@code agentic.namespace} > 宿主主类包名第二段（如 {@code com.example.app}
 * → {@code travel}）> {@code spring.application.name} 去尾段 > {@code app} 兜底。
 * 框架代码自此禁业务字面量兜底（${travel. 兜底串 / "travel:" 前缀常量 / travel_ MDC 键，E-96 全类清偿）。</p>
 */
public final class AgenticNamespace {

    /** 显式命名空间键（本批新键白名单唯一条目，无默认=触发推导） */
    public static final String NAMESPACE_KEY = "agentic.namespace";

    /** 三态兜底（E-96 链尾） */
    public static final String APP_FALLBACK = "app";

    private final String namespace;

    private AgenticNamespace(String namespace) {
        this.namespace = namespace;
    }

    public static AgenticNamespace of(String namespace) {
        String normalized = sanitize(namespace);
        if (normalized == null) {
            throw new IllegalArgumentException("agentic.namespace 非法: " + namespace);
        }
        return new AgenticNamespace(normalized);
    }

    public String getNamespace() {
        return namespace;
    }

    /**
     * E-99 键域前缀：默认推导 travel → {@code travel:}，现网 Redis 键逐字节不变。
     */
    public String prefix() {
        return namespace + ":";
    }

    /**
     * 三态之二：主类包名第二段（如 {@code com.example.app} → {@code example}）；
     * 无第二段或段非法返回 null（回落链继续）。
     */
    public static String fromMainClassPackage(String packageName) {
        if (packageName == null || packageName.isBlank()) {
            return null;
        }
        String[] segments = packageName.split("\\.");
        return segments.length >= 2 ? sanitize(segments[1]) : null;
    }

    /**
     * 三态之三：{@code spring.application.name} 去尾段（如 {@code example-planning} → {@code example}）；
     * 单段名返回 null（回落 app）。
     */
    public static String fromApplicationName(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        int cut = name.lastIndexOf('-');
        return cut > 0 ? sanitize(name.substring(0, cut)) : null;
    }

    /**
     * BL-3b：环境解析入口——读 {@code agentic.namespace}（R8 桥接落盘保证有值；显式设置即显式值），
     * 规范化失败回落 {@link #APP_FALLBACK}（框架语义兜底）。框架/业务运行时 ns 唯一读取通道。
     */
    public static String resolve(org.springframework.core.env.Environment env) {
        String sanitized = sanitize(env.getProperty(NAMESPACE_KEY));
        return sanitized != null ? sanitized : APP_FALLBACK;
    }

    /** 段规范化：小写 + 合法字符集 {@code [a-z0-9][a-z0-9_-]*}，非法返回 null */
    public static String sanitize(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.strip().toLowerCase(Locale.ROOT);
        return value.isEmpty() || !value.matches("[a-z0-9][a-z0-9_-]*") ? null : value;
    }
}
