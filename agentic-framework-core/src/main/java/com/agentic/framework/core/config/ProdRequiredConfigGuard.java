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

    @Override
    public void postProcessEnvironment(org.springframework.core.env.ConfigurableEnvironment env,
                                       org.springframework.boot.SpringApplication application) {
        boolean enforce = Boolean.parseBoolean(env.getProperty("agentic.common.prod-required.enforce", "false"));
        if (!enforce && !java.util.Arrays.asList(env.getActiveProfiles()).contains("prod")) {
            return;
        }
        // CR-C1：travel.common.* 双读兼容层终删（CQ-E4 到期；修订⑤：committed yml 已落
        // agentic.* 主键载体值等价+缺省面双录——guard.enabled 缺省 true/keys 缺省空=不静默失能）。
        String guardSwitch = env.getProperty("agentic.common.prod-required-guard.enabled", "true");
        if ("false".equalsIgnoreCase(guardSwitch)) {
            return;
        }
        java.util.TreeSet<String> required = new java.util.TreeSet<>();
        // CW-H1 V5：默认改空（业务 yml agentic.common.prod-required.base 承载）
        String base = env.getProperty("agentic.common.prod-required.base", "");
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
        // CY-E6 op b5：生产形态下必填键集合为空=守卫未生效（EnvironmentPostProcessor 早于日志装配，
        // 沿用本类 System.out 单行留档）。审计修复：生产形态判定与上方提前返回处同一口径
        //（getActiveProfiles 含 prod）——原写法比对 spring.profiles.active 整串，多 profile 时漏判。
        if (required.isEmpty() && java.util.Arrays.asList(env.getActiveProfiles()).contains("prod")) {
            System.out.println("[ProdRequiredConfigGuard] 生产形态下必填键集合为空，守卫未生效");
        }
        // CW-H1 V5：禁用值默认改空（业务 yml 承载）
        String devDefaultsCfg = env.getProperty("agentic.common.prod-required.dev-defaults", "");
        java.util.Set<String> devDefaults = new java.util.TreeSet<>();
        for (String d : devDefaultsCfg.split(",")) {
            if (!d.isBlank()) {
                devDefaults.add(d.trim());
            }
        }
        String forbiddenCfg = env.getProperty("agentic.common.prod-required.forbidden-prefixes", "");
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
