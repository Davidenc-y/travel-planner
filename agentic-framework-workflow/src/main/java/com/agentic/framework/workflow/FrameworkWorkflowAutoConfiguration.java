package com.agentic.framework.workflow;

import com.agentic.framework.cancellation.ChatCancellationPubSubProperties;
import com.agentic.framework.trace.TraceProperties;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * 框架工作流装配（BE-9b 壳，BF-9 实质化；E-68/E-70）。
 *
 * <p>Properties 通道：TraceProperties（{@code travel.trace.*}）+
 * ChatCancellationPubSubProperties（{@code travel.chat.cancellation.*}）既有键绑定（键零触碰），
 * 注册迁至本类 @EnableConfigurationProperties（原 @Component 走三扫描锚退役）。
 * 零 @Bean 维持：拦截器族（TokenUsage/ModelRoute/QuotaShortCircuit）需 ChatModel/网关上下文，
 * WorkflowNode SPI 实现滞留业务侧（BF-7b 四节点）——在无模型上下文的应用强注册=启动风险，
 * 移动件经宿主扫描锚原样。</p>
 */
@AutoConfiguration
@ConditionalOnProperty(prefix = "agentic.framework.workflow", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties({ChatCancellationPubSubProperties.class, TraceProperties.class})
public class FrameworkWorkflowAutoConfiguration {
    // BF-9：E-68 实质化=Properties 通道（零 @Bean 原因盘点见类 Javadoc）
}
