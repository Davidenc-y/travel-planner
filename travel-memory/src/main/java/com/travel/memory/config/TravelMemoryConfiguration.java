package com.travel.memory.config;

import com.travel.memory.shortterm.ShortTermMemoryProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * travel-memory 业务侧装配面（BK-audit1，2026-10-11）：BK-4b 会话域三包迁入后，
 * ShortTermMemoryProperties 原 FrameworkMemoryAutoConfiguration @EnableConfigurationProperties
 * 注册随框架 @Bean 删除而丢失（消费方=SummaryAssembler/SessionFinalizer/WindowComposer）——
 * 本配置类经 MemoryModuleMarker 锚扫描注册（planning 组合根），键前缀 travel.memory.shortterm 零变。
 */
@Configuration
@EnableConfigurationProperties(ShortTermMemoryProperties.class)
public class TravelMemoryConfiguration {
}
