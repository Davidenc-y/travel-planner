package com.agentic.framework.gateway.core;

import java.util.List;

/**
 * BP-5（R3 冻结）：模型注册表快照行对象——组件名与既有 Map 行键名逐字对齐
 * （key/roles/selectable/enabled/endpointMode），声明序=序列化序=原 LinkedHashMap
 * put 序（㊵ 禁同义改名）。脱敏面不变：禁 baseUrl/apiKeyEnv（MM-6 口径）。
 * record 不可变组件=原逐行 unmodifiableMap 包装的形态等价升级；消费方只读。
 */
public record ModelSummary(String key, List<String> roles, boolean selectable,
                           boolean enabled, String endpointMode) {

    public ModelSummary {
        roles = roles == null ? List.of() : List.copyOf(roles);
    }

    /** 快照行键名冻结清单（与组件名逐字相等，测试断言锚） */
    public static final List<String> KEY_NAMES =
            List.of("key", "roles", "selectable", "enabled", "endpointMode");
}
