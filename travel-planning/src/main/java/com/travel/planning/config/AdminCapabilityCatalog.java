package com.travel.planning.config;

import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * CV-D4：能力矩阵目录（travel.admin.capabilities yml 单源）。绑定面=Binder.get(env)
 * + Bindable.mapOf（**C10 四探针判例**：POJO-map 作为 properties 对象唯一属性不绑，
 * mapOf 直绑面=实锚绿面）；非 ConfigurableEnvironment/未声明=空矩阵（展示面 fail-soft）。
 */
@Component
public class AdminCapabilityCatalog {

    /** 能力项（label=展示名；roles=可见角色集）。 */
    public record Capability(String label, List<String> roles) {
    }

    private final Map<String, Capability> capabilities;

    public AdminCapabilityCatalog(Environment environment) {
        Map<String, Capability> bound = Map.of();
        if (environment instanceof ConfigurableEnvironment ce) {
            bound = Binder.get(ce)
                    .bind("travel.admin.capabilities",
                            Bindable.mapOf(String.class, Capability.class))
                    .orElse(Map.of());
        }
        this.capabilities = Map.copyOf(bound);
    }

    /** 只读矩阵（key=能力键）。 */
    public Map<String, Capability> capabilities() {
        return capabilities;
    }
}
