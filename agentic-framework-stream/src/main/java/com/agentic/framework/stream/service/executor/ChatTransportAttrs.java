package com.agentic.framework.stream.service.executor;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * R5.1：流式传输请求装配单点——preferences/anchorIds 两键的 put/get 唯一定义。
 *
 * <p>MVC {@code ChatController} 与 WebFlux {@code ChatStreamWebfluxController}
 * 只做"HTTP 体 → ChatTransportAttrs.put → ChatStreamService"，不再各自内联
 * put/get；键名与消费侧 {@link ChatStreamService} 的读取契约一致。</p>
 *
 * <p>null 语义与现网一致（迁移自两端控制器原 if 守卫）：preferences 为 null
 * 不放入、anchorIds 为 null 或空列表不放入——不是"放入 null"。</p>
 */
public final class ChatTransportAttrs {

    /** CV-H1⑨：传输键中性化（业务命名退役）——payload.preferences/payload.refs；
     *  预检 grep=仅本类进程内读写（前端/网关零参与），外部零消费面同 commit 等价迁移 */
    public static final String KEY_PREFERENCES = "payload.preferences";
    public static final String KEY_ANCHOR_IDS = "payload.refs";

    /** E-86③（BJ-1 2026-10-10）：类级 static final 单例披露——框架静态工具形态，
     * 方法内散装 new 收敛至此；裸配置保持不变（convertValue Map→DTO 与原行为等价）。 */
    // CI-D3：裸 mapper 收敛 JsonOps 单源（getMapper 复杂场景面；加配置披露同②——
    // 读写同走新单源 round-trip 不变，序列化字节语义保持变化，禁字节断言）
    private static final ObjectMapper MAPPER = com.agentic.framework.core.util.JsonOps.getMapper();

    private ChatTransportAttrs() {
    }

    /** BO-3：管道值中性化为 Map（BO-3 协议族收敛——业务 DTO 在业务边界转换，框架零 DTO 类型引用）。 */
    public static final void put(Map<String, Object> attrs, Map<String, Object> preferences, List<Long> anchorIds) {
        if (anchorIds != null && !anchorIds.isEmpty()) {
            attrs.put(KEY_ANCHOR_IDS, anchorIds);
        }
        if (preferences != null) {
            attrs.put(KEY_PREFERENCES, preferences);
        }
    }

    /** 兼容形态：历史调用方直传任意对象（如业务 DTO）时经 Jackson 归一为 Map，语义与直传 Map 等价。 */
    @SuppressWarnings("unchecked")
    public static final Map<String, Object> preferences(Map<String, Object> attrs) {
        Object prefs = attrs.get(KEY_PREFERENCES);
        if (prefs == null) {
            return null;
        }
        if (prefs instanceof Map) {
            return (Map<String, Object>) prefs;
        }
        try {
            return MAPPER.convertValue(prefs, Map.class);
        } catch (Exception e) {
            return null;
        }
    }

    public static final List<Long> anchorIds(Map<String, Object> attrs) {
        Object ids = attrs.get(KEY_ANCHOR_IDS);
        if (ids instanceof List<?> list) {
            return list.stream()
                    .filter(x -> x instanceof Number)
                    .map(x -> ((Number) x).longValue())
                    .toList();
        }
        return List.of();
    }
}
