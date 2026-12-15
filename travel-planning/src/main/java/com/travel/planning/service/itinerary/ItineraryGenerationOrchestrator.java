package com.travel.planning.service.itinerary;

import com.travel.planning.service.itinerary.ItineraryGraphExecutor;
import com.travel.planning.service.itinerary.ItineraryPersistenceService;
import com.travel.planning.service.itinerary.ItineraryResumeCoordinator;
import com.travel.planning.service.export.MindmapGenerator;

import com.travel.planning.service.itinerary.ItineraryService;

import com.travel.planning.service.itinerary.ItinerarySliceWriter;

import com.travel.planning.service.itinerary.ItineraryDtoAssembler;

import com.alibaba.cloud.ai.graph.CompiledGraph;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.travel.common.dto.ItineraryGenerateRequestDTO;
import com.travel.common.dto.ItineraryResponseDTO;
import com.travel.common.entity.itinerary.Itinerary;
import com.travel.common.entity.profile.TravelProfile;
import com.travel.common.enums.ItineraryStatus;
import com.travel.common.exception.BusinessException;
import com.travel.common.exception.ErrorCode;
import com.travel.common.exception.ItineraryGenerationException;
import com.travel.common.util.JsonUtils;
import com.agentic.framework.core.content.GuardService; // BZ-1b: migrated, bean via GuardDomainConfig
import com.travel.domain.memory.longterm.ProfileContextAssembler;
import com.travel.memory.facade.MemoryFacade;
import com.travel.memory.prompt.PromptTemplates;
import com.travel.planning.repository.ItineraryMapper;
import com.agentic.framework.trace.core.TraceContext;
import com.travel.planning.weather.WeatherContextBuilder;
import com.travel.planning.workflow.ItineraryStateMachineProperties;
import com.travel.planning.workflow.TravelWorkflowBuilder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;

/**
 * M10-1c：行程生成编排器（自 ItineraryService 拆出）。
 *
 * <p>职责：安全防护 → 追溯填充 → 幂等分派 → 画像/初始状态构建 → GENERATING 占位 →
 * 图执行 → 费用提取/mindmap 兜底 → 终态持久化 → 会话天块 → 画像更新。
 * 保持 F52/F90/M4-7/M4-8/M8-9/M6-51 全部语义。</p>
 */
@Slf4j
@Component
public class ItineraryGenerationOrchestrator {

    /** M4-7（修复 4）：mindmap 兜底 LLM 调用超时（秒） */
    private static final long MINDMAP_TIMEOUT_SECONDS = 60;

    private final ItineraryMapper itineraryMapper;
    private final TravelWorkflowBuilder workflowBuilder;
    private final MemoryFacade memoryFacade;
    private final MindmapGenerator mindmapGenerator;
    private final ProfileContextAssembler profileContextAssembler;
    private final GuardService guardService;
    private final PromptTemplates promptTemplates;
    private final ItineraryPersistenceService persistenceService;
    private final ItineraryStateMachineProperties stateMachineProps;
    private final ItineraryDtoAssembler dtoAssembler;
    private final ItineraryGraphExecutor graphExecutor;
    private final ItineraryResumeCoordinator resumeCoordinator;
    private final ItinerarySliceWriter sliceWriter;
    private final WeatherContextBuilder weatherContextBuilder;
    /** CQ-B1：拼装出口单点守护（消毒+围栏，关闭=字节等价）。 */
    private final ItineraryPromptGuard itineraryPromptGuard;

    /** CY 事故修复（2026-12-15）：每用户轮次配额——此前只覆盖聊天轮，表单生成不查不记（未装配=跳过，直构测试零行为）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.travel.domain.service.quota.UserQuotaService userQuotaService;

    public ItineraryGenerationOrchestrator(ItineraryMapper itineraryMapper,
                                           TravelWorkflowBuilder workflowBuilder,
                                           MemoryFacade memoryFacade,
                                           MindmapGenerator mindmapGenerator,
                                           ProfileContextAssembler profileContextAssembler,
                                           GuardService guardService,
                                           PromptTemplates promptTemplates,
                                           ItineraryPersistenceService persistenceService,
                                           ItineraryStateMachineProperties stateMachineProps,
                                           ItineraryDtoAssembler dtoAssembler,
                                           ItineraryGraphExecutor graphExecutor,
                                           ItineraryResumeCoordinator resumeCoordinator,
                                           ItinerarySliceWriter sliceWriter,
                                           WeatherContextBuilder weatherContextBuilder,
                                           ItineraryPromptGuard itineraryPromptGuard) {
        this.itineraryMapper = itineraryMapper;
        this.workflowBuilder = workflowBuilder;
        this.memoryFacade = memoryFacade;
        this.mindmapGenerator = mindmapGenerator;
        this.profileContextAssembler = profileContextAssembler;
        this.guardService = guardService;
        this.promptTemplates = promptTemplates;
        this.persistenceService = persistenceService;
        this.stateMachineProps = stateMachineProps;
        this.dtoAssembler = dtoAssembler;
        this.graphExecutor = graphExecutor;
        this.resumeCoordinator = resumeCoordinator;
        this.sliceWriter = sliceWriter;
        this.weatherContextBuilder = weatherContextBuilder;
        this.itineraryPromptGuard = itineraryPromptGuard;
    }

    /** 生成主流程（model 校验与 ModelRoutingContext 由入口 Service 负责）。 */
    public ItineraryResponseDTO generate(ItineraryGenerateRequestDTO req, Long userId) {
        if (userId == null || userId <= 0) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "用户未登录");
        }
        String guardInput = String.join(" ", req.getDestination(),
                req.getInterests() == null ? "" : String.join(",", req.getInterests()),
                req.getParty() == null ? "" : req.getParty());
        var guard = guardService.check(String.valueOf(userId), guardInput);
        if (!guard.allowed()) {
            throw new BusinessException(com.travel.common.exception.ErrorCode.GUARD_INJECTION_BLOCKED.code(), guard.reason());
        }
        if (TraceContext.active()) {
            TraceContext.Holder h = TraceContext.current();
            h.trace.setUserId(userId);
            h.trace.setSessionId(req.getSessionId());
            h.addPath("itinerary");
        }

        Itinerary existing = itineraryMapper.findByClientRequestIdAndUser(
                req.getClientRequestId(), userId);
        if (existing != null) {
            log.info("幂等命中: clientRequestId={}, status={}",
                    req.getClientRequestId(), existing.getStatus());
            if (stateMachineProps.isEnabled()) {
                switch (String.valueOf(existing.getStatus())) {
                    case "GENERATED", "CONFIRMED" -> {
                        return toDto(existing);
                    }
                    case "GENERATING" -> {
                        if (resumeCoordinator.isZombie(existing)) {
                            return resumeCoordinator.resumeExisting(existing);
                        }
                        throw new BusinessException(ErrorCode.ITINERARY_PROCESSING, "行程正在生成中，请稍后重试或使用继续生成");
                    }
                    case "FAILED" -> {
                        return resumeCoordinator.resumeExisting(existing);
                    }
                    default -> {
                        return toDto(existing);
                    }
                }
            }
            return toDto(existing);
        }

        // CY 事故修复（2026-12-15）：表单路径纳入每用户轮次配额——幂等命中（上面已返回）不查，
        // 真正要花模型的地方才查；超限 40309。此前只有聊天轮受每用户配额约束
        if (userQuotaService != null) {
            userQuotaService.checkQuota(userId);
        }

        TravelProfile profile = memoryFacade.getOrCreateProfile(userId);
        String profileContext = profileContextAssembler.assemble(profile);
        String userInput = buildUserInput(req);
        // M15-1：出行天气确定性注入（weather.enabled=false 时为空串，行为等价）
        String weatherContext = weatherContextBuilder.build(
                req.getDestination(), req.getStartDate(), req.getDays());
        // CQ-B1：拼装出口单点守护——旧序前置（profile→weather→userInput 字节保持）+消毒+围栏
        userInput = itineraryPromptGuard.guard(profileContext, weatherContext, userInput);
        Map<String, Object> initialState = new HashMap<>();
        initialState.put("userInput", userInput);
        initialState.put("userId", userId);
        initialState.put("retryCount", 0);
        initialState.put("retrievalQuery", buildRetrievalQuery(req));
        // M14-1b：消费水平/出行人数确定性下传（供 itinerary_optimize 餐费硬约束）
        if (profile != null && profile.getConsumeLevel() != null) {
            initialState.put("consumeLevel", profile.getConsumeLevel());
        }
        if (req.getParty() != null && !req.getParty().isBlank()) {
            initialState.put("party", req.getParty());
        }

        Long taskId = null;
        Itinerary entity = buildEntity(req, userId, ItineraryStatus.GENERATED.name(),
                null, null, null);
        if (stateMachineProps.isEnabled()) {
            entity.setStatus(ItineraryStatus.GENERATING.name());
            try {
                persistenceService.insertGenerating(entity);
                taskId = entity.getId();
            } catch (DuplicateKeyException dke) {
                log.warn("行程并发双发幂等转重读: clientRequestId={}", req.getClientRequestId());
                Itinerary winner = itineraryMapper.findByClientRequestIdAndUser(
                        req.getClientRequestId(), userId);
                if (winner != null && "GENERATED".equals(winner.getStatus())) {
                    return toDto(winner);
                }
                throw new BusinessException(ErrorCode.ITINERARY_PROCESSING, "行程正在生成中，请稍后重试或使用继续生成");
            }
            initialState.put(com.travel.planning.workflow.SnapshotNodeWrapper.TASK_ID_KEY, taskId);
        }

        long start = System.currentTimeMillis();
        try {
            CompiledGraph graph = workflowBuilder.buildWorkflow();
            OverAllState finalState = graphExecutor.execute(graph, initialState,
                    tokens -> {
                        if (userQuotaService != null && tokens > 0) {
                            userQuotaService.recordUsage(userId, tokens);
                        }
                    });
            String itineraryJson = finalState.value("itinerary", "").toString();
            String mindmapJson = finalState.value("mindmap", "").toString();
            // 2026-12-07 实弹修正：产物结构守卫——子代理输出为异常文本/空壳（预算用尽、供应商限流）时不得落库为
            // GENERATED；按生成失败处理（状态机标 FAILED、可续跑）。聊天路径第一轮已有同款"全段降级=失败"口径。
            String outputReject = com.travel.planning.workflow.ItineraryOutputGuard.rejectReason(itineraryJson);
            if (outputReject != null) {
                log.warn("行程产物未通过结构守卫，按生成失败处理: destination={}, itineraryLen={}",
                        req.getDestination(), itineraryJson.length());
                throw new ItineraryGenerationException(outputReject);
            }
            long cost = System.currentTimeMillis() - start;
            log.info("工作流执行完成: 耗时={}ms, itineraryLen={}, mindmapLen={}",
                    cost, itineraryJson.length(), mindmapJson.length());

            BigDecimal estimatedCost = dtoAssembler.estimatedCostFrom(itineraryJson);
            String finalMindmap = mindmapJson;
            if (finalMindmap == null || finalMindmap.isBlank()) {
                finalMindmap = graphExecutor.withTimeout(() -> {
                    ItineraryResponseDTO.MindmapData mindmap = mindmapGenerator.generate(
                            req.getDestination() + req.getDays() + "日游",
                            req.getDestination(), req.getDays(),
                            req.getBudget() != null ? req.getBudget().toString() : null,
                            itineraryJson);
                    return JsonUtils.toJson(mindmap);
                }, MINDMAP_TIMEOUT_SECONDS, "思维导图生成");
            }

            entity.setContent(itineraryJson);
            entity.setMindmapData(finalMindmap);
            entity.setEstimatedCost(estimatedCost);
            if (stateMachineProps.isEnabled()) {
                persistenceService.updateCompleted(taskId, ItineraryStatus.GENERATED.name(),
                        itineraryJson, finalMindmap, estimatedCost);
            } else {
                try {
                    persistenceService.insert(entity);
                } catch (DuplicateKeyException dke) {
                    log.warn("行程并发双发幂等转重读: clientRequestId={}", req.getClientRequestId());
                    Itinerary winner = itineraryMapper.findByClientRequestIdAndUser(
                            req.getClientRequestId(), userId);
                    if (winner != null) {
                        return toDto(winner);
                    }
                    throw dke;
                }
            }
            entity.setStatus(ItineraryStatus.GENERATED.name());
            log.info("行程生成成功: id={}, destination={}, cost={}",
                    entity.getId(), req.getDestination(), estimatedCost);

            sliceWriter.writeAfterGenerated(req.getSessionId(), entity.getId(), itineraryJson);
            memoryFacade.recordTrip(userId, req.getDestination(),
                    JsonUtils.toJson(req.getInterests()), entity.getTitle(),
                    req.getBudget(), req.getParty());
            return dtoAssembler.toResponseDTO(entity, false);
        } catch (Exception e) {
            if (stateMachineProps.isEnabled() && taskId != null) {
                try {
                    persistenceService.updateStatus(taskId, ItineraryStatus.FAILED.name());
                } catch (Exception markEx) {
                    log.warn("行程失败状态标记异常: taskId={}, {}", taskId, markEx.getMessage());
                }
            }
            // CY-D4 op1（N-3）：预算超限（40303 族）原样重抛——不裹进行程异常丢失语义
            com.travel.domain.service.support.ModelQuotaExceptionSupport.rethrowIfBudgetExceeded(e);
            // CY 事故修复（2026-12-15）：额度类原样上抛（单次请求用量门 40314 / 账户额度 40303 / 模型不可用 40302）——
            // 此前表单路径一律裹成“行程生成失败: …”，用户看不到真实原因
            com.travel.domain.service.support.ModelQuotaExceptionSupport.rethrowIfQuotaExceeded(e);
            if (e instanceof ItineraryGenerationException ige) {
                throw ige;
            }
            log.error("行程生成失败: {}", e.getMessage(), e);
            throw new ItineraryGenerationException(buildUpstreamMessage(e), e);
        }
    }

    /** Entity → DTO（复用 ResumeCoordinator 的可续口径）。 */
    private ItineraryResponseDTO toDto(Itinerary entity) {
        return dtoAssembler.toResponseDTO(entity, resumeCoordinator.isResumable(entity));
    }

    private String buildUserInput(ItineraryGenerateRequestDTO req) {
        return promptTemplates.itineraryUserInput().formatted(
                req.getDestination(),
                req.getDays(),
                req.getBudget() != null ? req.getBudget() + "元" : "不限",
                req.getInterests() != null ? req.getInterests() : "不限",
                req.getParty() != null ? req.getParty() : "不限",
                req.getStartDate() != null ? req.getStartDate() : "未指定");
    }

    private static String buildRetrievalQuery(ItineraryGenerateRequestDTO req) {
        StringBuilder sb = new StringBuilder("目的地：").append(req.getDestination());
        if (req.getInterests() != null && !req.getInterests().isEmpty()) {
            sb.append("\n兴趣：").append(String.join("、", req.getInterests()));
        }
        return sb.toString();
    }

    private static Itinerary buildEntity(ItineraryGenerateRequestDTO req, Long userId,
                                         String status, String content, String mindmap,
                                         BigDecimal estimatedCost) {
        Itinerary entity = new Itinerary();
        entity.setUserId(userId);
        entity.setDestination(req.getDestination());
        entity.setDays(req.getDays());
        entity.setBudget(req.getBudget());
        entity.setInterests(JsonUtils.toJson(req.getInterests()));
        entity.setParty(req.getParty());
        entity.setStartDate(req.getStartDate());
        entity.setStatus(status);
        entity.setTitle(req.getDestination() + req.getDays() + "日游");
        entity.setContent(content);
        entity.setMindmapData(mindmap);
        entity.setEstimatedCost(estimatedCost);
        entity.setClientRequestId(req.getClientRequestId());
        entity.setSessionId(req.getSessionId());
        return entity;
    }

    /** 沿异常链查找 DashScope WebClient 响应异常并透出上游响应体。 */
    public static String buildUpstreamMessage(Throwable e) {
        Throwable cur = e;
        while (cur != null) {
            if (cur instanceof WebClientResponseException wcre) {
                String body = wcre.getResponseBodyAsString();
                if (body != null && !body.isBlank()) {
                    return cur.getMessage() + " | upstreamBody="
                            + body.substring(0, Math.min(300, body.length()));
                }
            }
            cur = cur.getCause();
        }
        return e != null ? e.getMessage() : "unknown";
    }
}
