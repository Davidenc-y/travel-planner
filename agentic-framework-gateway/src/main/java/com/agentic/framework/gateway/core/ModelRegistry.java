package com.agentic.framework.gateway.core;

import com.agentic.framework.gateway.config.AgenticGatewayModelProperties;

import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * M7：模型注册表——启动加载、校验与查询的单一事实源。
 *
 * <p>校验：key 唯一；apiKeyEnv 缺失（环境/System.getenv 均无）→ 该模型标记 disabled + WARN
 * （不阻断启动，D7）。查询：get / requireSelectable（未注册/未启用/不可选抛 GatewayException，
 * D6 入口快速失败语义的注册表侧实现）/ defaultOf(role)（角色默认，跳过 disabled）。</p>
 */
@Slf4j
public class ModelRegistry {

    /** CO-H1a：volatile=热重建原子换引用面（rebuild 后读方立见新表）。 */
    // CV-H8c③：byKey/byRole 合并单一 volatile 快照（同帧换引用——重建中途读方不再见两表错帧）。
    private record Snapshot(Map<String, ModelDescriptor> byKey, Map<String, List<ModelDescriptor>> byRole) {
    }

    private volatile Snapshot snapshot;

    private Map<String, ModelDescriptor> byKey() {
        Snapshot s = snapshot;
        return s != null ? s.byKey() : Map.of();
    }

    private Map<String, List<ModelDescriptor>> byRole() {
        Snapshot s = snapshot;
        return s != null ? s.byRole() : Map.of();
    }

    public ModelRegistry(AgenticGatewayModelProperties.Registry properties, Environment environment) {
        rebuild(properties, environment);
    }

    /** CO-H1a：热重建公有 API（原子换 byKey/byRole 两 volatile 引用——key 重复 ISE/none 哨兵/
     *  dualCarrierState 三语义逐字保留=构造逻辑原样搬入）。调用面=业务侧
     *  AgenticModelRefreshListener（rebind+diff+条件重建）。 */
    public void rebuild(AgenticGatewayModelProperties.Registry properties, Environment environment) {
        Map<String, ModelDescriptor> raw = new LinkedHashMap<>();
        for (ModelDescriptor d : properties.getModels()) {
            // CL-C7：none 哨兵=冷克隆占位（yml ${AI_EMBEDDING_MODEL:none} 缺 env 载体）——
            // 跳过注册+WARN（非 ISE；EmbeddingConfig 消费侧走降级装配）。
            if ("none".equals(d.key())) {
                log.warn("[ModelRegistry] none 哨兵条目跳过注册（冷克隆占位，AI_EMBEDDING_MODEL 未设置）");
                continue;
            }
            ModelDescriptor prev = raw.putIfAbsent(d.key(), d);
            if (prev != null) {
                throw new IllegalArgumentException("模型注册表 key 重复: " + d.key());
            }
        }

        Map<String, ModelDescriptor> resolved = new LinkedHashMap<>();
        for (ModelDescriptor d : raw.values()) {
            ModelDescriptor current = d;
            if (current.enabled() && missingApiKeyEnv(environment, current)) {
                log.warn("[ModelRegistry] 模型 {} 的 apiKeyEnv={} 未配置，标记 disabled",
                        current.key(), current.apiKeyEnv());
                current = current.withEnabled(false);
            }
            resolved.put(current.key(), current);
        }
        // 保持 yml 声明顺序（selectable 列表与角色默认的确定性来源）

        Map<String, List<ModelDescriptor>> roles = new LinkedHashMap<>();
        for (ModelDescriptor d : resolved.values()) {
            for (String role : d.roles()) {
                roles.computeIfAbsent(role, k -> new ArrayList<>()).add(d);
            }
        }
        Map<String, List<ModelDescriptor>> frozen = new LinkedHashMap<>();
        roles.forEach((role, list) -> frozen.put(role, List.copyOf(list)));

        // CV-H8b②（审计修订）：enabled 且解析后空表=fail-fast——必须在换快照之前判定：
        // 热重建路径上"抛异常保持现行表"的承诺不能被已换上的空表打破。合法空表两种：
        // 显式 allow-empty=true；或配置条目全为 none 哨兵（冷克隆占位=显式弃用，无需再置键）。
        if (properties.isEnabled() && resolved.isEmpty() && !properties.isAllowEmpty()
                && !allSentinelEntries(properties)) {
            throw new IllegalStateException("模型注册表为空（enabled=true, models="
                    + properties.getModels().size() + "）——补 agentic.ai.model-registry.models，"
                    + "或显式置 agentic.ai.model-registry.allow-empty=true 放行空表");
        }
        // CV-H8c③：单快照一次赋值（byKey/byRole 同帧可见）
        this.snapshot = new Snapshot(
                Collections.unmodifiableMap(new LinkedHashMap<>(resolved)),
                Collections.unmodifiableMap(frozen));
        if (properties.isEnabled() && resolved.isEmpty()) {
            log.warn("[ModelRegistry] 注册表为空（{}）——LLM 网关路由面不可用（health DOWN 承载）",
                    properties.isAllowEmpty() ? "allow-empty=true 显式放行"
                            : "全部条目为 none 哨兵（冷克隆占位）");
        }
        long enabledCount = resolved.values().stream().filter(ModelDescriptor::enabled).count();
        if (enabledCount == 0) {
            // CK-E3：enabled 模型数=0（apiKeyEnv 全缺→全 disabled）——启动面 WARN 升 ERROR；
            // 不拒启（disabled+WARN 逐模型保留），可观测面由 AgenticGatewayHealthIndicator DOWN 承载。
            log.error("[ModelRegistry] enabled 模型数=0——网关模型路由不可用面（health DOWN 承载，不拒启）");
        }
        // CN-H2：同键双载体检测（E-158 前提显性化）——apiKeyEnv 同时被 OS env 与属性源
        // （Nacos/committed yml）承载：同值 WARN（双载体在案，替代 ISE 风险）；异值 WARN
        // （Spring 占位符 env 优先语义显性化）。零拒启零改值——纯观测面。
        // 2026-12-10 修订：属性源载体值改取"非系统源"——environment.getProperty 会先命中
        // systemEnvironment（OS env 自己也是属性源），原写法只要 OS env 有键就恒报"同值"双载体
        // （.env 起服时每个启用的模型各一行假阳性 WARN），而真正的"属性源另持有异值"反而报不出来。
        for (ModelDescriptor d : resolved.values()) {
            if (!d.enabled() || d.apiKeyEnv() == null) {
                continue;
            }
            String state = dualCarrierState(System.getenv(d.apiKeyEnv()),
                    configSourcePropertyValue(environment, d.apiKeyEnv()));
            if (state != null) {
                log.warn("[ModelRegistry] 模型 {} 的 apiKeyEnv={} 双载体在场（OS env+属性源）：{}"
                                + "（同值=双载体确认面；异值=env 优先生效，属性源值被遮蔽）",
                        d.key(), d.apiKeyEnv(), state);
            }
        }
        log.info("[ModelRegistry] 模型注册表加载: enabled={}, models={}, selectable={}, "
                        + "main默认={}, light默认={}",
                properties.isEnabled(), byKey().size(),
                listEnabledSelectable().stream().map(ModelDescriptor::key).toList(),
                safeDefault("main"), safeDefault("light"));
    }

    /** 配置条目全为 none 哨兵（且至少一条）=冷克隆显式弃用；空列表不算。 */
    private static boolean allSentinelEntries(AgenticGatewayModelProperties.Registry properties) {
        List<ModelDescriptor> models = properties.getModels();
        return models != null && !models.isEmpty()
                && models.stream().allMatch(d -> d != null && "none".equals(d.key()));
    }

    private static boolean missingApiKeyEnv(Environment environment, ModelDescriptor d) {
        if (d.apiKeyEnv() == null || d.apiKeyEnv().isBlank()) {
            return false;
        }
        String property = environment != null ? environment.getProperty(d.apiKeyEnv()) : null;
        String systemEnv = System.getenv(d.apiKeyEnv());
        return (property == null || property.isBlank()) && (systemEnv == null || systemEnv.isBlank());
    }

    private String safeDefault(String role) {
        try {
            return defaultOf(role).key();
        } catch (GatewayException e) {
            return null;
        }
    }

    public Optional<ModelDescriptor> get(String key) {
        return Optional.ofNullable(byKey().get(key));
    }

    /** D6：请求级 model 必须已注册、enabled 且 selectable，否则抛 GatewayException。 */
    public ModelDescriptor requireSelectable(String key) {
        ModelDescriptor d = byKey().get(key);
        if (d == null) {
            throw new GatewayException("模型未注册: " + key);
        }
        if (!d.enabled()) {
            throw new GatewayException("模型未启用: " + key);
        }
        if (!d.selectable()) {
            throw new GatewayException("模型不可选择: " + key);
        }
        return d;
    }

    /** 角色默认模型（跳过 disabled；无可用默认抛 GatewayException）。 */
    public ModelDescriptor defaultOf(String role) {
        List<ModelDescriptor> candidates = byRole().getOrDefault(role, List.of());
        return candidates.stream()
                .filter(ModelDescriptor::enabled)
                .findFirst()
                .orElseThrow(() -> new GatewayException("角色缺少可用默认模型: " + role));
    }

    /** 前端模型清单（enabled 且 selectable；Batch 2 /api/v1/models 使用）。 */
    public List<ModelDescriptor> listEnabledSelectable() {
        Set<String> keys = new LinkedHashSet<>();
        List<ModelDescriptor> out = new ArrayList<>();
        for (ModelDescriptor d : byKey().values()) {
            if (d.enabled() && d.selectable() && keys.add(d.key())) {
                out.add(d);
            }
        }
        return List.copyOf(out);
    }

    /**
     * MM-6：注册表全量描述符只读快照（脱敏——仅 key/roles/enabled/selectable/endpointMode，
     * 禁 baseUrl 明文与 apiKeyEnv；既有四查询方法零变更）。BP-5：行对象化——
     * {@link ModelSummary} 组件与原 Map 键逐字对齐（㊵）。
     */
    public List<ModelSummary> snapshot() {
        List<ModelSummary> out = new ArrayList<>();
        for (ModelDescriptor d : byKey().values()) {
            out.add(new ModelSummary(d.key(), d.roles(), d.selectable(), d.enabled(), d.endpointMode()));
        }
        return List.copyOf(out);
    }

    /** CV-H1②：角色集配置驱动（agentic.ai.roles；缺省 main/light/mid=等价；装配面 setRoles 注入） */
    private java.util.List<String> roles = java.util.List.of("main", "light", "mid");

    private static final java.util.Set<String> ALLOWED_ROLES = java.util.Set.of("main", "light", "mid");

    /** OS env / JVM 属性在 Environment 里的两个系统源名——是 OS env 的投影，不算独立的"属性源载体"。 */
    private static final Set<String> SYSTEM_SOURCES = Set.of(
            StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
            StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);

    public void setRoles(java.util.List<String> roles) {
        this.roles = roles == null || roles.isEmpty()
                ? java.util.List.of("main", "light", "mid") : List.copyOf(roles);
    }

    /** CW-H6：校验角色集 ⊆ {main, light, mid}，越界抛 ISE。 */
    public void validateRoles() {
        for (String r : this.roles) {
            if (r == null || !ALLOWED_ROLES.contains(r)) {
                throw new IllegalStateException("agentic.ai.roles contains unsupported role: " + r
                        + " (allowed: " + ALLOWED_ROLES + ")");
            }
        }
    }

    /** CV-H1②：primary 角色=首位（ModelRoutingContext 挂接语义面）。 */
    public boolean isPrimaryRole(String role) {
        return roles != null && !roles.isEmpty() && roles.get(0).equals(role);
    }

    /** MM-6：角色绑定实际解析结果（角色集=agentic.ai.roles 驱动；无可用默认为 null）。BW-8③：mid 纳入。 */
    public Map<String, String> roleBindings() {
        Map<String, String> m = new LinkedHashMap<>();
        for (String r : roles) {
            m.put(r, safeDefault(r));
        }
        return Collections.unmodifiableMap(m);
    }

    /** CN-H2：双载体状态分类纯函数（包级可见=单测直连）——null=单载体（env 或属性源恰一）。 */
    static String dualCarrierState(String envValue, String propValue) {
        if (envValue == null || propValue == null) {
            return null;
        }
        return envValue.equals(propValue) ? "同值" : "异值";
    }

    /**
     * 属性源载体值（2026-12-10 修订）：按属性源优先级取第一个持有该键的<b>非系统</b>属性源的原始值；
     * systemEnvironment / systemProperties 是 OS env 的投影而非独立载体，跳过；都没有则返回 null。
     */
    static String configSourcePropertyValue(Environment environment, String key) {
        if (key == null || !(environment instanceof ConfigurableEnvironment configurable)) {
            return null;
        }
        for (PropertySource<?> source : configurable.getPropertySources()) {
            if (SYSTEM_SOURCES.contains(source.getName()) || source instanceof SystemEnvironmentPropertySource) {
                continue;
            }
            if (source.containsProperty(key)) {
                Object value = source.getProperty(key);
                return value == null ? null : String.valueOf(value);
            }
        }
        return null;
    }

    /** CO-H1a：diff 比对面（快照 volatile 读——listener 重建前比对描述符集）。 */
    public Map<String, ModelDescriptor> snapshotByKey() {
        return byKey();
    }
}
