package com.agentic.framework.core.config;

/**
 * CK-E3：prod profile 必填 fail-fast——NACOS_ADDR 通用恒检 + 各服务自声明 travel.common.prod-required-keys。
 * 非 prod profile 零影响；travel.common.prod-required-guard.enabled=false 可关。
 * 注册：travel-common/src/main/resources/META-INF/spring.factories
 *   org.springframework.boot.env.EnvironmentPostProcessor=com.agentic.framework.core.config.ProdRequiredConfigGuard
 */
public class ProdRequiredConfigGuard implements org.springframework.boot.env.EnvironmentPostProcessor {

    private static final java.util.Set<String> DEV_DEFAULTS = java.util.Set.of("localhost", "127.0.0.1");

    @Override
    public void postProcessEnvironment(org.springframework.core.env.ConfigurableEnvironment env,
                                       org.springframework.boot.SpringApplication application) {
        if (!java.util.Arrays.asList(env.getActiveProfiles()).contains("prod")) {
            return;
        }
        if ("false".equalsIgnoreCase(env.getProperty("travel.common.prod-required-guard.enabled", "true"))) {
            return;
        }
        java.util.TreeSet<String> required = new java.util.TreeSet<>();
        required.add("NACOS_ADDR");
        // CL-C5：新键 agentic.common.prod-required-keys 优先，旧键 travel.common.prod-required-keys
        // 桥接兼容（两键并存期；值合并去重——旧键消费面=存量部署/Nacos 载体零破坏）。
        String newExtra = env.getProperty("agentic.common.prod-required-keys", "");
        String oldExtra = env.getProperty("travel.common.prod-required-keys", "");
        for (String k : (newExtra + "," + oldExtra).split(",")) {
            if (!k.isBlank()) {
                required.add(k.trim());
            }
        }
        java.util.List<String> bad = new java.util.ArrayList<>();
        for (String key : required) {
            String v = env.getProperty(key);
            if (v == null || v.isBlank() || DEV_DEFAULTS.contains(v.trim()) || v.trim().startsWith("192.168.")) {
                bad.add(key);
            }
        }
        if (!bad.isEmpty()) {
            throw new IllegalStateException("CK-E3: prod 必填配置缺失或为 dev 默认值: " + bad);
        }
    }
}
