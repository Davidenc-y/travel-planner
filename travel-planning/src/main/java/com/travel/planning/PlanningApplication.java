package com.travel.planning;

import com.travel.common.CommonMarker;
import com.travel.domain.ChatDomainMarker;
import com.travel.memory.MemoryModuleMarker;
import com.agentic.framework.stream.ChatStreamMarker;
import com.agentic.framework.workflow.FrameworkWorkflowMarker;
import com.agentic.framework.stream.cancellation.FrameworkCancellationMarker;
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
        FrameworkCancellationMarker.class,  // agentic-framework-workflow（BE-9b，com.agentic.framework.stream.cancellation）
        FrameworkMemoryMarker.class,        // agentic-framework-memory（BE-10b，com.agentic.framework.memory）        // agentic-framework-workflow（BE-9b，com.agentic.framework.trace）
        // CG-D2：event bus 家族 @Component 三件（RedisStreamEventBus/EventConsumerRegistry/
        // WritebackDlqStore）迁 com.agentic.framework.etl.event 后窄包扫描锚（boot 冒烟拦截注册面缺口）
}, scanBasePackages = "com.agentic.framework.etl.event")
// BR-5（R4）：残留三字符串扫描面（async/cache/lock "belt-and-braces"）删除——R4 四核实锚
// 三包 0 实体 @Component（AutoConfig imports 主通道唯一注册面，BF 时代双注册卫生清零）。
// E-2fix（二次审批 2026-09-18）：E-1a 三 mapper 迁 com.travel.memory.repository 后超出 MyBatis-Plus
// 自动扫描根（com.travel.planning），8081 启动即 ReliabilityStatsService 缺 AgentTraceMapper bean——
// 显式双包扫描对齐 webflux（TravelStreamWebfluxApplication 同款），单测不起全上下文故漏检，双进程冒烟拦截。
@MapperScan({"com.travel.planning.repository", "com.travel.domain.repository", "com.travel.memory.repository", "com.travel.common.repository"})
@EnableFeignClients(basePackages = "com.travel.domain.client")
@EnableScheduling
// M7：模型网关装配 BJ-8b 起经 AiGatewayAutoConfiguration（imports 主通道）+travel.ai.model-registry 门控原样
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
