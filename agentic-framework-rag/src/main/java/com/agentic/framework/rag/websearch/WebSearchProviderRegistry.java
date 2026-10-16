package com.agentic.framework.rag.websearch;

import com.agentic.framework.rag.config.AgenticRagProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * M9-2：搜索源注册表（复用 ModelRegistry 范式）。
 *
 * <p>选择：providers 配置按 priority 升序取首个 enabled 源；单源失败自动降级
 * 下一源（failover）；全挂返回 empty（调用方静默降级）。providers 为空时保留
 * M8-4 传统单源语义（总开关控制 duckduckgo/MCP）。</p>
 *
 * <p><b>BT-9 策略统一（E-72 两步 re-key）</b>：类型硬编码注入点
 * （{@code ObjectProvider<TavilyWebSearchAdapter>}+{@code ObjectProvider<McpWebSearchAdapter>}）
 * 收敛为 {@code ObjectProvider<WebSearchPort>} 统一收集+按 {@link WebSearchPort#providerName()}
 * 自报名 re-key 收录（同名 warn 保留先到）——新增搜索源零改本类。</p>
 *
 * <p><b>形态披露（为何 ObjectProvider 惰性而非 Map 直注）</b>：{@link WebSearchFacade}
 * （@Primary 出口门面）本身 implements WebSearchPort 且注入本类——Map 直注会在本类构造期
 * 强制实例化全部 Port Bean 含门面=构造期自引用环（BeanCurrentlyInCreation）。故首次
 * {@link #search} 时惰性收录并按类型豁免门面（门面=出口非源）。</p>
 */
@Slf4j
@Component
public class WebSearchProviderRegistry {

    /** BO-2a（E-103①）：注入迁 AgenticRagProperties.WebSearch 嵌套镜像（R4）。 */
    private final AgenticRagProperties.WebSearch properties;
    private final ObjectProvider<WebSearchPort> ports;
    private final Map<String, WebSearchPort> available = new HashMap<>();
    private volatile boolean registered;

    @Autowired
    public WebSearchProviderRegistry(AgenticRagProperties.WebSearch properties,
                                     ObjectProvider<WebSearchPort> ports) {
        this.properties = properties;
        this.ports = ports;
    }

    /** 测试注入：直接给可用端口表（键=providerName 语义）。 */
    WebSearchProviderRegistry(AgenticRagProperties.WebSearch properties,
                              Map<String, WebSearchPort> available) {
        this.properties = properties;
        this.ports = null;
        this.available.putAll(available);
        this.registered = true;
    }

    /** BT-9：惰性收录（首次 search 触发；E-72 两步=按类型收集→按 providerName re-key）。 */
    private void ensureRegistered() {
        if (registered) {
            return;
        }
        synchronized (this) {
            if (registered) {
                return;
            }
            for (WebSearchPort port : ports) {
                if (port instanceof WebSearchFacade) {
                    continue; // 门面=出口非源（@Primary 统一出口，不入收录表防自引用）
                }
                String name = port.providerName();
                if (name == null || name.isBlank()) {
                    log.warn("[WebSearch] 端口自报名缺失，跳过收录: {}", port.getClass().getSimpleName());
                    continue;
                }
                WebSearchPort prev = available.putIfAbsent(name, port);
                if (prev != null) {
                    log.warn("[WebSearch] 端口名 '{}' 重复收录，保留先到: kept={}, skipped={}",
                            name, prev.getClass().getSimpleName(), port.getClass().getSimpleName());
                }
            }
            registered = true;
        }
    }

    /**
     * 按优先级尝试 enabled 搜索源；全部失败返回 empty。
     * 传统模式（providers 空且 duckduckgo 可用）直接委托 MCP。
     */
    public Optional<WebSearchPort.WebSearchResult> search(String query) {
        ensureRegistered();
        if (!properties.isEnabled()) {
            return Optional.empty();
        }
        var providers = properties.enabledProviders();
        if (providers.isEmpty() && (properties.getProviders() == null
                || properties.getProviders().isEmpty())) {
            WebSearchPort legacy = available.get("duckduckgo");
            if (legacy != null && properties.isProviderEnabled("duckduckgo")) {
                return legacy.search(query);
            }
            return Optional.empty();
        }
        if (providers.isEmpty()) {
            log.warn("[WebSearch] 总开关开启但无 enabled 搜索源，返回 empty");
            return Optional.empty();
        }
        for (AgenticRagProperties.WebSearch.ProviderProperties p : providers) {
            WebSearchPort port = available.get(p.getName());
            if (port == null) {
                log.warn("[WebSearch] 注册表无可用端口，跳过 provider={}", p.getName());
                continue;
            }
            Optional<WebSearchPort.WebSearchResult> result = port.search(query);
            if (result.isPresent()) {
                return result;
            }
            log.warn("[WebSearch] provider={} 失败，尝试下一源", p.getName());
        }
        return Optional.empty();
    }
}
