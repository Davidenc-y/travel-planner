package com.agentic.framework.stream;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

/**
 * BE-5b：框架流式装配壳（方案附录 A 同构；E-63 防双注册）。
 *
 * <p>零 @Bean（BE-5b 已审计约束，BF-3 维持）：@Component bean（SseStreamAdapter/StreamPayloadMapper/
 * ChatStreamProperties/service 子包）经 PlanningApplication 的 ChatStreamMarker 扫描锚与
 * KnowledgeApplication 显式类名单选择性装配（knowledge 禁 service 子包上下文——硬约束），
 * AutoConfiguration 注册 service Bean 会在 knowledge 上下文强注 chat-domain 依赖 bean=启动失败。
 * 本壳仅叠加 agentic.framework.stream.enabled 总开关（缺省 true=现状等价）；BF-3 完成包名中立化
 * （com.travel.core.stream 11 库类并入本包，零 bean 零装配 delta），@Bean 化留 BF-9 按本约束重评。</p>
 */
@AutoConfiguration
@ConditionalOnProperty(prefix = "agentic.framework.stream", name = "enabled", havingValue = "true", matchIfMissing = true)
public class FrameworkStreamAutoConfiguration {
    // BF-3：包名统一完成；零 @Bean=BE-5b knowledge 硬约束（AutoConfig @Bean 化会破坏之），BF-9 按约束重评
}
