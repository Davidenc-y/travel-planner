package com.agentic.framework.core;

import java.util.Locale;

/**
 * E-96 命名空间契约（BL-1a）：框架键域命名空间的单一推导入口。
 *
 * <p>三态优先级=显式 {@code agentic.namespace} > 宿主主类包名第二段（如 {@code com.acme.demo} → {@code acme}）> {@code spring.application.name} 去尾段 > {@code app} 兜底。
 * 框架代码自此禁业务字面量兜底（${travel. 兜底串 / "travel:" 前缀常量 / travel_ MDC 键，E-96 全类清偿）。</p>
 */
public final class AgenticNamespace {

    /** 显式命名空间键（本批新键白名单唯一条目，无默认=触发推导） */
    public static final String NAMESPACE_KEY = "agentic.namespace";

    /** CX-H2：派生只读标记键（NamespaceBridgePostProcessor 写回；true=值非显式配置）。 */
    public static final String DERIVED_KEY = "agentic.namespace.derived";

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
     * 三态之二：主类包名第二段（如 {@code com.acme.demo} → {@code acme}）；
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
     * BL-3b / CW-H3 P1：环境解析入口——读 {@code agentic.namespace}，规范化失败回落 {@link #APP_FALLBACK}；
     * 若 {@code agentic.namespace.require-explicit=true} 且无显式配置则启动失败。
     */
    public static String resolve(org.springframework.core.env.Environment env) {
        String raw = env == null ? null : env.getProperty(NAMESPACE_KEY);
        String sanitized = sanitize(raw);
        boolean requireExplicit = env != null
                && Boolean.parseBoolean(env.getProperty("agentic.namespace.require-explicit", "false"));
        // CX-H2 op1b：派生标记面——桥接写回推导值后 require-explicit 必须拒（防架空）
        if (requireExplicit && "true".equals(env.getProperty(DERIVED_KEY))) {
            // CX 实弹修正（2026-12-07）：桥接（CX-H2）会把派生值写回 agentic.namespace，原实现在"取到命名空间"处
            // 提前返回，下面的 require-explicit 分支在生产形态下永不可达——实弹 require-explicit=true + 命名空间
            // 留空照常起服。派生标记须先于返回值判断。
            throw new IllegalStateException(
                    "agentic.namespace.require-explicit=true but namespace was derived");
        }
        if (sanitized != null) {
            return sanitized;
        }
        if (requireExplicit) {
            throw new IllegalStateException(
                    "agentic.namespace.require-explicit=true requires explicit agentic.namespace");
        }
        org.slf4j.LoggerFactory.getLogger(AgenticNamespace.class)
                .warn("[AgenticNamespace] agentic.namespace 未显式配置：回落为 {}；prod 环境必须显式配置", APP_FALLBACK);
        return APP_FALLBACK;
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
