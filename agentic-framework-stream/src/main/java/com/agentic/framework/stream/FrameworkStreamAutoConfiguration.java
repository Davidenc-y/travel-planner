package com.agentic.framework.stream;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

/**
 * BE-5b：框架流式装配壳（方案附录 A 同构；E-63 防双注册）。
 *
 * <p>零 @Bean：改名包类（SseStreamAdapter/StreamPayloadMapper/ChatStreamProperties/service 子包）
 * 经 PlanningApplication 的 ChatStreamMarker 扫描锚与 KnowledgeApplication 显式类名单选择性装配
 * （knowledge 禁 service 子包上下文——硬约束），AutoConfiguration 注册 service Bean 会破坏该约束。
 * 本壳仅叠加 agentic.framework.stream.enabled 总开关（缺省 true=现状等价），供发布批真实装配迁移。</p>
 */
@AutoConfiguration
@ConditionalOnProperty(prefix = "agentic.framework.stream", name = "enabled", havingValue = "true", matchIfMissing = true)
public class FrameworkStreamAutoConfiguration {
    // 修订2：仅装配 com.agentic.framework.* 新包 SPI；平移类保留 @Component 走组件扫描；一切 @Bean 加 @ConditionalOnMissingBean 防双注册
}
