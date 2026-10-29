package com.agentic.framework.stream.config;

import com.agentic.framework.stream.cancellation.ChatCancellationPubSubProperties;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * 取消广播 Properties 装配（CH-C2① 闸门 B boot 冒烟修正）。
 *
 * <p>CH-C2① 曾把 {@link ChatCancellationPubSubProperties} 的
 * &#64;EnableConfigurationProperties 从 workflow AutoConfiguration（&#64;ConditionalOnAgenticWorkflow）
 * 迁入 FrameworkStreamAutoConfiguration（&#64;ConditionalOnAgenticStream=SseEmitter 类路径+键）——
 * planning boot 冒烟即断：广播器/订阅者（ChatCancellationPubSubConfig，宿主 marker 无条件扫描面）
 * 注入 properties 失败=planning 宿主 stream 门不活时两类扫描 bean 必断。**依赖决定条件**：扫描面
 * 无条件 ⇒ 其依赖的 properties 注册也须无条件——本装配零条件（对照 CG 时代 workflow 门仅是
 * 历史居所巧合；workflow 门假而扫描 bean 在的宿主旧世界同样必断）。</p>
 *
 * <p>注册面唯一（FrameworkStreamAutoConfiguration 不再承载本 Properties）。</p>
 */
@AutoConfiguration
@EnableConfigurationProperties(ChatCancellationPubSubProperties.class)
public class FrameworkCancellationPropertiesAutoConfiguration {
}
