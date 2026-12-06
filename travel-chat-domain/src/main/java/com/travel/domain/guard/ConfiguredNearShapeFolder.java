package com.travel.domain.guard;

import com.agentic.framework.core.content.GuardProperties;
import com.agentic.framework.core.content.GuardTextNormalizer;
import com.agentic.framework.core.content.GuardVariantFolder;
import org.springframework.stereotype.Component;

import java.util.Map;

/** CW-E5a：近形替换折叠器（读 nearShapePairs 逐对替换；空表=supports false）。 */
@Component
public class ConfiguredNearShapeFolder implements GuardVariantFolder {

    private final GuardProperties properties;

    public ConfiguredNearShapeFolder(GuardProperties properties) {
        this.properties = properties;
    }

    @Override
    public String name() {
        return "near-shape";
    }

    @Override
    public String fold(String lower) {
        Map<String, String> pairs = properties.nearShapeMap(); // CX-F4b：k=v 列表派生（live 实例逐 fold 读）
        if (pairs == null || pairs.isEmpty() || lower == null || lower.isEmpty()) {
            return lower;
        }
        String s = lower;
        for (Map.Entry<String, String> e : pairs.entrySet()) {
            if (e.getKey() != null && !e.getKey().isEmpty()) {
                s = s.replace(e.getKey(), e.getValue() == null ? "" : e.getValue());
            }
        }
        return s;
    }
}
