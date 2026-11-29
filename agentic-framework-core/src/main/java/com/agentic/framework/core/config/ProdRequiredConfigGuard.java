package com.agentic.framework.core.config;

/**
 * CK-E3：prod profile 必填 fail-fast——NACOS_ADDR 通用恒检 + 各服务自声明必填键。
 * CR-C1（audit1 注释同步）：双读兼容层已终删——单源 agentic.common.prod-required-keys
 * （旧 travel.common.* 键不再生效；残留声明被忽略→必填集缺员→prod 启动拦=主动暴露非静默）。
 * 非 prod profile 零影响；guard.enabled 单源 agentic.common.prod-required-guard.enabled（缺省 true）。
 * 注册（CO-C4 订正：注册点在 agentic-framework-core，travel-common 空 spring.factories 已删）：
 * agentic-framework-core/src/main/resources/META-INF/spring.factories
 *   org.springframework.boot.env.EnvironmentPostProcessor=\
 *   com.agentic.framework.core.config.ProdRequiredConfigGuard
 */
public class ProdRequiredConfigGuard implements org.springframework.boot.env.EnvironmentPostProcessor {

    private static final java.util.Set<String> DEV_DEFAULTS = java.util.Set.of("localhost", "127.0.0.1");

    @Override
    public void postProcessEnvironment(org.springframework.core.env.ConfigurableEnvironment env,
                                       org.springframework.boot.SpringApplication application) {
        if (!java.util.Arrays.asList(env.getActiveProfiles()).contains("prod")) {
            return;
        }
        // CR-C1：travel.common.* 双读兼容层终删（CQ-E4 到期；修订⑤：committed yml 已落
        // agentic.* 主键载体值等价+缺省面双录——guard.enabled 缺省 true/keys 缺省空=不静默失能）。
        String guardSwitch = env.getProperty("agentic.common.prod-required-guard.enabled", "true");
        if ("false".equalsIgnoreCase(guardSwitch)) {
            return;
        }
        java.util.TreeSet<String> required = new java.util.TreeSet<>();
        // CV-H1⑤：必填基集外置（缺省 NACOS_ADDR=现值逐字等价；业务 yml agentic.common.prod-required.base 承载）
        String base = env.getProperty("agentic.common.prod-required.base", "NACOS_ADDR");
        for (String k : base.split(",")) {
            if (!k.isBlank()) {
                required.add(k.trim());
            }
        }
        // CR-C1：单源——仅 agentic.common.prod-required-keys（旧键不再生效=兼容层终删面；
        // 旧键残留声明被忽略→必填集缺员→prod 启动拦=安全回归面主动暴露非静默）。
        String newExtra = env.getProperty("agentic.common.prod-required-keys", "");
        for (String k : newExtra.split(",")) {
            if (!k.isBlank()) {
                required.add(k.trim());
            }
        }
        // CV-H1⑤：禁用值外置（dev-defaults/forbidden-prefixes 缺省=现值逐字等价）
        String devDefaultsCfg = env.getProperty("agentic.common.prod-required.dev-defaults", "localhost,127.0.0.1");
        java.util.Set<String> devDefaults = new java.util.TreeSet<>();
        for (String d : devDefaultsCfg.split(",")) {
            if (!d.isBlank()) {
                devDefaults.add(d.trim());
            }
        }
        String forbiddenCfg = env.getProperty("agentic.common.prod-required.forbidden-prefixes", "192.168.");
        java.util.List<String> forbidden = new java.util.ArrayList<>();
        for (String pfx : forbiddenCfg.split(",")) {
            if (!pfx.isBlank()) {
                forbidden.add(pfx.trim());
            }
        }
        java.util.List<String> bad = new java.util.ArrayList<>();
        for (String key : required) {
            String v = env.getProperty(key);
            boolean hitForbidden = false;
            for (String pfx : forbidden) {
                if (v != null && v.trim().startsWith(pfx)) {
                    hitForbidden = true;
                    break;
                }
            }
            if (v == null || v.isBlank() || devDefaults.contains(v == null ? "" : v.trim()) || hitForbidden) {
                bad.add(key);
            }
        }
        if (!bad.isEmpty()) {
            throw new IllegalStateException("CK-E3: prod 必填配置缺失或为 dev 默认值: " + bad);
        }
    }
}
