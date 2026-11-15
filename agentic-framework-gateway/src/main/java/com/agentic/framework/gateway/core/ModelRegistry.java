package com.agentic.framework.gateway.core;

import com.agentic.framework.gateway.config.AgenticGatewayModelProperties;

import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;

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
    private volatile Map<String, ModelDescriptor> byKey;
    private volatile Map<String, List<ModelDescriptor>> byRole;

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
        this.byKey = Collections.unmodifiableMap(new LinkedHashMap<>(resolved));

        Map<String, List<ModelDescriptor>> roles = new LinkedHashMap<>();
        for (ModelDescriptor d : resolved.values()) {
            for (String role : d.roles()) {
                roles.computeIfAbsent(role, k -> new ArrayList<>()).add(d);
            }
        }
        Map<String, List<ModelDescriptor>> frozen = new LinkedHashMap<>();
        roles.forEach((role, list) -> frozen.put(role, List.copyOf(list)));
        this.byRole = Collections.unmodifiableMap(frozen);

        long enabledCount = resolved.values().stream().filter(ModelDescriptor::enabled).count();
        if (enabledCount == 0) {
            // CK-E3：enabled 模型数=0（apiKeyEnv 全缺→全 disabled）——启动面 WARN 升 ERROR；
            // 不拒启（disabled+WARN 逐模型保留），可观测面由 AgenticGatewayHealthIndicator DOWN 承载。
            log.error("[ModelRegistry] enabled 模型数=0——网关模型路由不可用面（health DOWN 承载，不拒启）");
        }
        // CN-H2：同键双载体检测（E-158 前提显性化）——apiKeyEnv 同时被 OS env 与属性源
        // （Nacos/committed yml）承载：同值 WARN（双载体在案，替代 ISE 风险）；异值 WARN
        // （Spring 占位符 env 优先语义显性化）。零拒启零改值——纯观测面。
        for (ModelDescriptor d : resolved.values()) {
            if (!d.enabled() || d.apiKeyEnv() == null) {
                continue;
            }
            String state = dualCarrierState(System.getenv(d.apiKeyEnv()),
                    environment.getProperty(d.apiKeyEnv()));
            if (state != null) {
                log.warn("[ModelRegistry] 模型 {} 的 apiKeyEnv={} 双载体在场（OS env+属性源）：{}"
                                + "（同值=双载体确认面；异值=env 优先生效，属性源值被遮蔽）",
                        d.key(), d.apiKeyEnv(), state);
            }
        }
        log.info("[ModelRegistry] 模型注册表加载: enabled={}, models={}, selectable={}, "
                        + "main默认={}, light默认={}",
                properties.isEnabled(), byKey.size(),
                listEnabledSelectable().stream().map(ModelDescriptor::key).toList(),
                safeDefault("main"), safeDefault("light"));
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
        return Optional.ofNullable(byKey.get(key));
    }

    /** D6：请求级 model 必须已注册、enabled 且 selectable，否则抛 GatewayException。 */
    public ModelDescriptor requireSelectable(String key) {
        ModelDescriptor d = byKey.get(key);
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
        List<ModelDescriptor> candidates = byRole.getOrDefault(role, List.of());
        return candidates.stream()
                .filter(ModelDescriptor::enabled)
                .findFirst()
                .orElseThrow(() -> new GatewayException("角色缺少可用默认模型: " + role));
    }

    /** 前端模型清单（enabled 且 selectable；Batch 2 /api/v1/models 使用）。 */
    public List<ModelDescriptor> listEnabledSelectable() {
        Set<String> keys = new LinkedHashSet<>();
        List<ModelDescriptor> out = new ArrayList<>();
        for (ModelDescriptor d : byKey.values()) {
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
        for (ModelDescriptor d : byKey.values()) {
            out.add(new ModelSummary(d.key(), d.roles(), d.selectable(), d.enabled(), d.endpointMode()));
        }
        return List.copyOf(out);
    }

    /** MM-6：角色绑定实际解析结果（main/mid/light 默认模型 key；无可用默认为 null）。BW-8③：mid 纳入。 */
    public Map<String, String> roleBindings() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("main", safeDefault("main"));
        m.put("mid", safeDefault("mid"));
        m.put("light", safeDefault("light"));
        return Collections.unmodifiableMap(m);
    }

    /** CN-H2：双载体状态分类纯函数（包级可见=单测直连）——null=单载体（env 或属性源恰一）。 */
    static String dualCarrierState(String envValue, String propValue) {
        if (envValue == null || propValue == null) {
            return null;
        }
        return envValue.equals(propValue) ? "同值" : "异值";
    }

    /** CO-H1a：diff 比对面（byKey 快照 volatile 读——listener 重建前比对描述符集）。 */
    public Map<String, ModelDescriptor> snapshotByKey() {
        return byKey;
    }
}
