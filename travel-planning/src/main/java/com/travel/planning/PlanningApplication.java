package com.travel.planning;

import com.travel.common.CommonMarker;
import com.travel.domain.ChatDomainMarker;
import com.travel.memory.MemoryModuleMarker;
import com.agentic.framework.stream.ChatStreamMarker;
import com.agentic.framework.workflow.FrameworkWorkflowMarker;
import com.agentic.framework.cancellation.FrameworkCancellationMarker;
import com.agentic.framework.trace.FrameworkTraceMarker;
import com.agentic.framework.memory.FrameworkMemoryMarker;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.mybatis.spring.annotation.MapperScan;

/**
 * 旅游行程规划服务启动类
 *
 * <p>核心模块：Agent 编排 + StateGraph 工作流 + 工具调用 + 行程 CRUD</p>
 *
 * <p>端口：8081</p>
 *
 * <p>M16-4 装配显式化：scanBasePackages 字符串通配改为 marker 类锚点
 * （basePackageClasses）——包重命名/迁移时编译失败而非 Bean 静默丢失。
 * 扫描范围与原 {"com.travel.planning","com.travel.common"} 完全一致（B3.0 摘除原
 * 第三锚点 com.travel.webmvc——该模块已删除（2026-09-14 D-1a；删除前仅剩空标记接口），其横切组件已分别由
 * ChatStreamMarker/CommonMarker 覆盖；ChatDomainMarker 经 BH-2a 迁至 com.travel.domain
 * （原与 PlanningMarker 同根包 com.travel.planning，跨 jar 合并语义不变）；
 * chat-domain 域配置单源见 classpath:application-chat.yml）。</p>
 *
 * @author david_ency
 * @version 1.0-SNAPSHOT
 * @since 2026-07-28
 */
@SpringBootApplication(scanBasePackageClasses = {
        PlanningMarker.class,       // travel-planning 本模块
        ChatDomainMarker.class,     // travel-chat-domain（BH-2a 迁 com.travel.domain，跨 jar）
        ChatStreamMarker.class,     // travel-chat-stream（com.agentic.framework.stream）
        CommonMarker.class,         // travel-common（TokenAuthService/MybatisPlusConfig/FileStorageProperties）
        MemoryModuleMarker.class,   // travel-memory（com.travel.memory，E-1c 新增：V1 契约/治理件 LlmGovernor 等）
        FrameworkWorkflowMarker.class,      // agentic-framework-workflow（BE-9b，com.agentic.framework.workflow）
        FrameworkCancellationMarker.class,  // agentic-framework-workflow（BE-9b，com.agentic.framework.cancellation）
        FrameworkTraceMarker.class,
        FrameworkMemoryMarker.class},  // agentic-framework-memory（BE-10b，com.agentic.framework.memory）        // agentic-framework-workflow（BE-9b，com.agentic.framework.trace）
        scanBasePackages = {"com.agentic.framework.async", "com.agentic.framework.cache", "com.agentic.framework.lock"}) // BF-1/BF-2：框架包名统一扫描面（belt-and-braces，AutoConfig.imports 为主通道）
// E-2fix（二次审批 2026-09-18）：E-1a 三 mapper 迁 com.travel.memory.repository 后超出 MyBatis-Plus
// 自动扫描根（com.travel.planning），8081 启动即 ReliabilityStatsService 缺 AgentTraceMapper bean——
// 显式双包扫描对齐 webflux（TravelStreamWebfluxApplication 同款），单测不起全上下文故漏检，双进程冒烟拦截。
@MapperScan({"com.travel.planning.repository", "com.travel.domain.repository", "com.travel.memory.repository", "com.travel.common.repository"})
@EnableFeignClients(basePackages = "com.travel.domain.client")
@EnableScheduling
// M7：模型网关装配（travel.ai.model-registry.enabled=true 时提供 chatModel/lightModel）
@Import(com.agentic.framework.gateway.config.GatewayAutoConfig.class)
public class PlanningApplication {

    public static void main(String[] args) {
        SpringApplication.run(PlanningApplication.class, args);
        System.out.println("""
                ===================================================
                  Travel Planning Service Started (port 8081)
                  旅游行程规划服务启动完成
                ===================================================
                """);
    }
}
