package com.travel.planning.controller;

import com.agentic.framework.core.namespace.AgenticNamespaceKeys;
import com.agentic.framework.core.exec.ExecutorRegistry;
import com.agentic.framework.core.exec.PoolSnapshot;
import com.agentic.framework.core.AgenticNamespace;
import com.travel.common.config.GrayReleaseManager;
import com.agentic.framework.etl.event.EventConsumerRegistry;
import com.travel.common.exception.BusinessException;
import com.travel.common.exception.ErrorCode;
import com.travel.common.result.R;
import com.travel.memory.knowledge.RagQualityCounters;
import com.travel.planning.service.AdminAccessService;
import com.travel.planning.service.admin.DataQualityService;
import com.travel.planning.service.admin.ReliabilityStatsService;
import com.travel.planning.service.admin.TurnLatencyService;
import com.travel.planning.util.auth.AuthUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import com.travel.planning.util.auth.RequirePermission;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * M11-3：可靠性看板（管理员）。毕设无角色列，用配置白名单 travel.admin.user-ids 门控。
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/admin/reliability")
public class AdminReliabilityController {

    private final ReliabilityStatsService reliabilityStatsService;
    private final AdminAccessService adminAccessService;

    /** CX-B4 审计补做：Redis 降级时预算分账三小项回读护栏的进程内计数器（optional；缺位=置 0）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.agentic.framework.gateway.guard.LLMBudgetGuard llmBudgetGuard;

    /** CX-C8：shadow 日账本（optional 注入=null=空数据面）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.travel.domain.constraint.StructQueryShadowLedger ledger;
    /** MI-6：灰度开关只读快照（GrayReleaseManager 聚合 Environment；不含动态写）。 */
    private final GrayReleaseManager grayReleaseManager;
    /** E-5a：数据质量端点聚合（outbox 计数+writeback Stream 积压+对账标记）。 */
    private final DataQualityService dataQualityService;
    /** E-5b：慢轮次端点聚合（t_agent_trace 按模型百分位+Top 明细）。 */
    private final TurnLatencyService turnLatencyService;
    /** RK-13/D-5：RAG 质量指标 Redis 读（BK-4a：前缀经配置键 travel.rag.quality.metrics-key-prefix 双上下文同值；CX-A2：空=按命名空间派生，与写端共用 RagQualityCounters.resolveKeyPrefix 单源，杜绝读写口径分叉）。 */
    @org.springframework.beans.factory.annotation.Value("${travel.rag.quality.metrics-key-prefix:}")
    private String ragQualityKeyPrefix;
    /** CX-A2：@PostConstruct 派生后的实际读前缀（resolveKeyPrefix 单源）。 */
    private String ragQualityPrefix;

    @jakarta.annotation.PostConstruct
    void resolveRagQualityPrefix() {
        this.ragQualityPrefix = com.travel.memory.knowledge.RagQualityCounters.resolveKeyPrefix(
                ragQualityKeyPrefix, agenticNamespace);
    }

    /** CX-A1：命名空间中立取值（E-145 迁移：@Value 直读退役，注入框架 bean；rag-quality 键面留 CX-A2）。 */
    private final AgenticNamespace agenticNamespace;
    private final StringRedisTemplate stringRedisTemplate;
    /** AL-3（GL-3）：事件消费者注册中心（AR-5 计数器的进程内读取面，travel-common @Component 既有装配）。 */
    private final EventConsumerRegistry eventConsumerRegistry;
    /** AY-2：预算限额展示口径；CI-A6 起读数改源=框架 AgenticGatewayModelProperties.Budget
     * （原 travel.ai.budget.* 三键无 yml 面、仅码默认 3000000/600000/true 与框架 Budget
     * 默认逐值相等=行为字节不变；预算真值执法点 LLMBudgetGuard 本就消费框架面）。
     * CL-A2：改持 Properties 引用（不再构造期拷贝三值），budget() 逐调用读=rebind 热更展示同步。 */
    private final com.agentic.framework.gateway.config.AgenticGatewayModelProperties gatewayModelProperties;

    /**
     * AY-2（注入形态修正）：@RequiredArgsConstructor 与 @Value 构造器参数不兼容
     * （Lombok 不处理 @Value，直构测试将拿到 0 限额=项目禁的反模式），改显式构造器——
     * 7 个 final 依赖原序成参 + 3 个 @Value 限额参数（AO 批 LLMBudgetGuard 三阈值同款先例）。
     * CI-A6：三 @Value 字面量退役，改注入框架 AgenticGatewayModelProperties 读 Budget。
     */
    public AdminReliabilityController(ReliabilityStatsService reliabilityStatsService,
                                      AdminAccessService adminAccessService,
                                      GrayReleaseManager grayReleaseManager,
                                      DataQualityService dataQualityService,
                                      TurnLatencyService turnLatencyService,
                                      AgenticNamespace agenticNamespace,
                                      StringRedisTemplate stringRedisTemplate,
                                      EventConsumerRegistry eventConsumerRegistry,
                                      com.agentic.framework.gateway.config.AgenticGatewayModelProperties gatewayModelProperties) {
        this.reliabilityStatsService = reliabilityStatsService;
        this.adminAccessService = adminAccessService;
        this.grayReleaseManager = grayReleaseManager;
        this.dataQualityService = dataQualityService;
        this.turnLatencyService = turnLatencyService;
        this.agenticNamespace = agenticNamespace;
        this.stringRedisTemplate = stringRedisTemplate;
        this.eventConsumerRegistry = eventConsumerRegistry;
        this.gatewayModelProperties = gatewayModelProperties;
    }

    @RequirePermission("reliability:view")
    @GetMapping("/stats")
    public R<Map<String, Object>> stats(@RequestParam(defaultValue = "7") Integer days) {
        Long userId = AuthUtils.resolveUserId();
        if (!adminAccessService.isAdmin(userId)) {
            throw new BusinessException(com.travel.common.exception.ErrorCode.ADMIN_FORBIDDEN.code(), "无权访问可靠性看板");
        }
        return R.ok(reliabilityStatsService.stats(days == null ? 7 : days));
    }

    /** RK-13/D-5：RAG 线上质量指标（近 7 日三指标聚合，Redis 日分片键 0 缺省；只读）。 */
    @RequirePermission("reliability:view")
    @GetMapping("/rag-quality")
    public R<Map<String, Object>> ragQuality() {
        Long userId = AuthUtils.resolveUserId();
        if (!adminAccessService.isAdmin(userId)) {
            throw new BusinessException(com.travel.common.exception.ErrorCode.ADMIN_FORBIDDEN.code(), "无权访问可靠性看板");
        }
        LocalDate today = LocalDate.now();
        List<String> days = new ArrayList<>();
        Map<String, List<Long>> metrics = new LinkedHashMap<>();
        // CY-D6 op3：孤儿指标接读——summaryvalidatefail + 守卫 WARN/DENY 类别计数
        // （键名=RagQualityCounters.incr 实际拼法 guardwarn.<category>/guarddeny.<category>）
        java.util.List<String> metricNames = new ArrayList<>(List.of("abstain", "lowconf", "degraded",
                "hallucflag", "judgefallback", "lowconfkept", "summaryvalidatefail"));
        for (com.agentic.framework.core.content.GuardCategory gc
                : com.agentic.framework.core.content.GuardCategory.values()) {
            metricNames.add("guardwarn." + gc.name().toLowerCase());
            metricNames.add("guarddeny." + gc.name().toLowerCase());
        }
        for (String metric : metricNames) {
            metrics.put(metric, new ArrayList<>());
        }
        for (int i = 6; i >= 0; i--) {
            String day = today.minusDays(i).toString();
            days.add(day);
            for (Map.Entry<String, List<Long>> e : metrics.entrySet()) {
                String v = stringRedisTemplate.opsForValue()
                        .get(ragQualityPrefix + day + ":" + e.getKey());
                e.getValue().add(parse0(v));
            }
        }
        Map<String, Object> totals = new LinkedHashMap<>();
        metrics.forEach((k, v) -> totals.put(k, v.stream().mapToLong(Long::longValue).sum()));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("days", days);
        body.put("metrics", metrics);
        body.put("totals", totals);
        return R.ok(body);
    }

    /** 0 缺省解析（键缺失=0；非数值容错 0） */
    private static long parse0(String v) {
        if (v == null || v.isBlank()) {
            return 0L;
        }
        try {
            return Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    /** MI-6：灰度开关快照（只读，不含动态写——动态切换留人工批次）。 */
    @RequirePermission("reliability:view")
    @GetMapping("/gray-release/snapshot")
    public R<Map<String, Object>> grayReleaseSnapshot() {
        Long userId = AuthUtils.resolveUserId();
        if (!adminAccessService.isAdmin(userId)) {
            throw new BusinessException(com.travel.common.exception.ErrorCode.ADMIN_FORBIDDEN.code(), "无权访问灰度快照");
        }
        return R.ok(grayReleaseManager.snapshot());
    }

    /**
     * E-5a：数据质量端点（纯读聚合）——outbox 未消费计数/writeback Stream 积压
     * （死信口径 F 案A：PEL 计数）/三端对账标记（check_consistency 未实现，
     * R19b 显式标记不伪造数据）。
     */
    @RequirePermission("reliability:view")
    @GetMapping("/data-quality")
    public R<Map<String, Object>> dataQuality() {
        Long userId = AuthUtils.resolveUserId();
        if (!adminAccessService.isAdmin(userId)) {
            throw new BusinessException(com.travel.common.exception.ErrorCode.ADMIN_FORBIDDEN.code(), "无权访问数据质量看板");
        }
        return R.ok(dataQualityService.dataQualitySnapshot());
    }

    /**
     * E-5b：慢轮次端点（纯读聚合）——t_agent_trace 按 model 分组 P50/P95/avg/count
     * + Top 慢轮次明细 10 条（只读 SQL 经 AgentTraceMapper 新增查询方法）。
     */
    @RequirePermission("reliability:view")
    @GetMapping("/turn-latency")
    public R<Map<String, Object>> turnLatency(@RequestParam(defaultValue = "7") Integer days) {
        Long userId = AuthUtils.resolveUserId();
        if (!adminAccessService.isAdmin(userId)) {
            throw new BusinessException(com.travel.common.exception.ErrorCode.ADMIN_FORBIDDEN.code(), "无权访问慢轮次看板");
        }
        return R.ok(turnLatencyService.turnLatency(days == null ? 7 : days));
    }

    /**
     * MM-8：灰度开关动态写覆盖层（内存覆盖，重启即失效）。
     *
     * <p>E-19④ 人工闸门：开关 {@code travel.gray.dynamic-write.enabled} 默认 false——
     * false 时本端点返回 405、覆盖层 no-op（代码可产出、启用须人工改配置）。
     * 变更审计：GrayReleaseManager 内输出 {@code [GrayOverride]} 日志行。</p>
     */
    @RequirePermission("gray:write")
    @PutMapping("/gray-release/{key}")
    public R<Map<String, Object>> overrideGrayRelease(@PathVariable String key,
                                                      @RequestParam boolean on) {
        Long userId = AuthUtils.resolveUserId();
        if (!adminAccessService.isAdmin(userId)) {
            throw new BusinessException(com.travel.common.exception.ErrorCode.ADMIN_FORBIDDEN.code(), "无权访问灰度动态写");
        }
        if (!grayReleaseManager.isDynamicWriteEnabled()) {
            // MM-8-fix（二次审批）：ResponseStatusException 不被 GlobalExceptionHandler 识别（吞成
            // 50000/HTTP 500），改走 BusinessException 通道——http-status-aligned 下 HTTP 405 可达客户端
            throw new BusinessException(ErrorCode.METHOD_NOT_ALLOWED, "灰度动态写未启用（travel.gray.dynamic-write.enabled=false）");
        }
        if (!grayReleaseManager.override(key, on)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "未知灰度键: " + key);
        }
        return R.ok(grayReleaseManager.snapshot());
    }

    /**
     * AL-3（GL-3）：事件消费者注册中心观测面外露（只读透传 status() 行列表——
     * channel/key/grayKey/running/lastConsumeAt/consumeCount/rejectCount；
     * AR-5 计数器此前仅进程内可读，此端点补齐观测闭环；零新依赖零新装配）。
     */
    @RequirePermission("reliability:view")
    @GetMapping("/event-consumers")
    public R<List<EventConsumerRegistry.ConsumerStatus>> eventConsumers() {
        Long userId = AuthUtils.resolveUserId();
        if (!adminAccessService.isAdmin(userId)) {
            throw new BusinessException(com.travel.common.exception.ErrorCode.ADMIN_FORBIDDEN.code(), "无权访问消费者注册中心");
        }
        return R.ok(eventConsumerRegistry.status());
    }

    /** AY-2：LLM 预算水位（只读）——权威口径=Redis 共享键 {ns}:ai:budget:*（AK-3b/AX 审计
     * 结论）；限额键与 ai-gateway LLMBudgetGuard 同源同默认（展示近似，行为权威在网关）。
     * Redis 异常 fail-open：used=0 + degraded=true（不阻断看板）。 */
    @RequirePermission("reliability:view")
    @GetMapping("/budget")
    public R<Map<String, Object>> budget() {
        Long userId = AuthUtils.resolveUserId();
        if (!adminAccessService.isAdmin(userId)) {
            throw new BusinessException(com.travel.common.exception.ErrorCode.ADMIN_FORBIDDEN.code(), "无权访问可靠性看板");
        }
        String budgetPrefix = agenticNamespace.prefix() + "ai:budget:";
        String dayKey = budgetPrefix + "d:" + LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
        String hourKey = budgetPrefix + "h:" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHH"));
        Map<String, Object> body = new LinkedHashMap<>();
        boolean degraded = false;
        try {
            body.put("dailyUsed", parse0(stringRedisTemplate.opsForValue().get(dayKey)));
            body.put("hourlyUsed", parse0(stringRedisTemplate.opsForValue().get(hourKey)));
            // CX-B4（B-2）：分账三小项（日/时各一组；键独立 {prefix}d:{date}:est/estn/cxl 与 h: 同构，主账本不动）
            body.put("estimatedTokens", parse0(stringRedisTemplate.opsForValue().get(dayKey + ":est")));
            body.put("estimatedTokensHour", parse0(stringRedisTemplate.opsForValue().get(hourKey + ":est")));
            body.put("estimatedCalls", parse0(stringRedisTemplate.opsForValue().get(dayKey + ":estn")));
            body.put("estimatedCallsHour", parse0(stringRedisTemplate.opsForValue().get(hourKey + ":estn")));
            body.put("cancelledCalls", parse0(stringRedisTemplate.opsForValue().get(dayKey + ":cxl")));
            body.put("cancelledCallsHour", parse0(stringRedisTemplate.opsForValue().get(hourKey + ":cxl")));
        } catch (Exception e) {
            degraded = true;
            body.put("dailyUsed", 0L);
            body.put("hourlyUsed", 0L);
            // 审计补做：原降级分支不带分账三小项（前端按缺键显示 0）——回读护栏进程内计数器并标注口径
            var guard = llmBudgetGuard;
            body.put("estimatedTokens", guard != null ? guard.estimatedTokensDay() : 0L);
            body.put("estimatedTokensHour", 0L);
            body.put("estimatedCalls", guard != null ? guard.estimatedCallsDay() : 0L);
            body.put("estimatedCallsHour", 0L);
            body.put("cancelledCalls", guard != null ? guard.cancelledCallsDay() : 0L);
            body.put("cancelledCallsHour", 0L);
            body.put("subLedgerSource", "process-fallback（本实例口径，非全实例）");
        }
        com.agentic.framework.gateway.config.AgenticGatewayModelProperties.Budget budget =
                gatewayModelProperties.getBudget();
        body.put("dailyLimit", budget.getDailyTokens());
        body.put("hourlyLimit", budget.getHourlyTokens());
        body.put("enabled", budget.isEnabled());
        body.put("dayKey", dayKey);
        body.put("hourKey", hourKey);
        body.put("degraded", degraded);
        // CX-B4（B-2）：口径注记——tokens=全部 ChatModel 喉道（含轻模型）；trace 只含主链，两者差=轻模型+估值+后台调用
        body.put("scopeNote", "tokens=全部 ChatModel 喉道（含轻模型）；trace 只含主链——两者差=轻模型+估值+后台调用");
        return R.ok(body);
    }

    /** CX-C8：shadow 量具只读端点——今日与近 7 日各 kind 的 total/ok/fallback/okRate/overlapRate/avgCostMs（含 ALL 与 ENFORCE）。 */
    @RequirePermission("reliability:view")
    @GetMapping("/structquery")
    public R<Map<String, Object>> structquery() {
        Long userId = AuthUtils.resolveUserId();
        if (!adminAccessService.isAdmin(userId)) {
            throw new BusinessException(com.travel.common.exception.ErrorCode.ADMIN_FORBIDDEN.code(), "无权访问可靠性看板");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        var today = java.time.LocalDate.now();
        // CX-C8 审计修正：原 "week" 是 6 天前那一天的快照；现 today=当日、week=近 7 日逐日求和
        var empty = java.util.Collections.<String, Object>emptyMap();
        body.put("today", ledger == null ? empty : ledger.view(today, today));
        body.put("week", ledger == null ? empty : ledger.view(today.minusDays(6), today));
        return R.ok(body);
    }

    /**
     * BD-3：线程池注册表观测面（只读快照）——每池 name/poolSize/active/queueSize/completed；
     * 注册表空转（无池注册）时返回空表（方案回滚表预设形态）；snapshot 异常 fail-open：
     * pools=[] + degraded=true（照 AY-2 budget 防线形态）。
     */
    @RequirePermission("reliability:view")
    @GetMapping("/executors")
    public R<Map<String, Object>> executors() {
        Long userId = AuthUtils.resolveUserId();
        if (!adminAccessService.isAdmin(userId)) {
            throw new BusinessException(com.travel.common.exception.ErrorCode.ADMIN_FORBIDDEN.code(), "无权访问可靠性看板");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        boolean degraded = false;
        List<PoolSnapshot> pools;
        try {
            pools = ExecutorRegistry.snapshot();
        } catch (Exception e) {
            degraded = true;
            pools = List.of();
        }
        body.put("pools", pools);
        body.put("degraded", degraded);
        return R.ok(body);
    }
}
