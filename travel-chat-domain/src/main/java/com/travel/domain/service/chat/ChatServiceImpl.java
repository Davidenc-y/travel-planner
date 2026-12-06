package com.travel.domain.service.chat;

import com.travel.domain.service.support.SessionOwnership;
import com.travel.domain.memory.SupervisorResultLedger;

import com.travel.domain.service.profile.ProfileCollector;
import com.travel.domain.service.session.ChatSessionQueryService;
import com.travel.domain.service.support.ChatGateSupport;
import com.travel.domain.service.support.ChatPreferenceLogSupport;
import com.travel.domain.service.support.ModelQuotaExceptionSupport;
import com.travel.domain.service.turn.TurnLifecycleService;


import com.travel.common.dto.ChatResponseDTO;
import com.travel.common.entity.chat.ChatMessage;
import com.travel.common.entity.chat.ChatMessageIdem;
import com.travel.common.entity.chat.ChatSession;
import com.travel.common.exception.BusinessException;
import com.travel.common.exception.ErrorCode;
import com.travel.common.enums.SessionStatus;
import com.agentic.framework.stream.cancellation.TurnGate;
import com.agentic.framework.gateway.core.ModelRegistry;
import com.agentic.framework.core.context.ModelRoutingContext;
import com.agentic.framework.stream.cancellation.TurnCancellationBroadcaster;
import com.agentic.framework.stream.cancellation.CancellationState;
import com.agentic.framework.stream.cancellation.CancellationTurnStateMachine;
import com.agentic.framework.stream.service.executor.ChatProgressListener;
import com.agentic.framework.stream.cancellation.TurnCancellation;
import com.agentic.framework.stream.cancellation.TurnInterruptedException;
import com.agentic.framework.stream.service.executor.ChatStreamExecutor;
import com.agentic.framework.stream.cancellation.registry.TurnCancellationRegistry;
import com.travel.common.config.ChatIntent;
import com.travel.memory.sessionstore.SessionStorePort;
import com.travel.memory.pipeline.ChatBreakpointStore;
import com.travel.domain.pipeline.ChatGuardStep;
import com.travel.domain.pipeline.ChatPersistenceStep;
import com.travel.domain.pipeline.ChatPreferenceStep;
import com.travel.domain.pipeline.ChatKnowledgeStep;
import com.travel.domain.pipeline.ChatIntentStep;
import com.travel.domain.pipeline.ChatMemoryStep;
import com.travel.domain.pipeline.ChatBudgetStep;
import com.travel.domain.pipeline.ChatRoutingStep;
import com.travel.memory.pipeline.ChatSessionGuardProperties;
import com.travel.memory.pipeline.ChatTitleProperties;
import com.travel.memory.shortterm.SessionFinalizer;
import com.agentic.framework.trace.core.ModelRouteTracker;
import com.agentic.framework.trace.core.TtftChannel;
import com.agentic.framework.trace.core.TraceContext;
import io.lettuce.core.RedisCommandInterruptedException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 聊天服务
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@Service
public class ChatServiceImpl implements ChatService {

    /** BW-13：业务载荷三 record（自框架 ChatStreamResult 迁入，形状逐字——业务语义归业务侧） */
    public record PreferenceSync(String destination, Integer days, String budget,
                                 String party, java.util.List<String> interests,
                                 String startDate) {
    }

    /** M25（E4 收尾）：偏好目的地 vs 锚定目的地冲突结构化信号（供前端提示条）。 */
    public record PreferenceConflict(String preferredDestination, String anchoredDestination,
                                     String source) {
    }

    /** M23（P-D）：done.suggestion 载荷（null=done.data 不追加该键，旧契约字节不变）。 */
    public record AnchorSuggestion(String type, Long itineraryId, String title) {
    }

    // CV 审计（R-4 余面②）：构造注入的 final 协作件按域归组为三个嵌套协作对象（pipeline/session/insight）；
    // 字段声明与原注释整体迁入各类；显式构造器与 Lombok @RequiredArgsConstructor 生成的逐位相同（25 参、声明序）
    // =13 处测试直构零扰动；引用点改为经协作对象委托，行为等价。

    /** T-5c：恢复注入开关（CO-B1：默认 true 与 committed yml 等值——E-33 缺省关保护对象已消失
     *  （T-5 八项验收达标+灰度期已过）；Nacos 压 false 仍可关=回退通道保留；负证据日志见协调器） */
    @org.springframework.beans.factory.annotation.Value(
            "${travel.chat.supervisor.resume-ledger.enabled:true}")
    private boolean resumeLedgerEnabled = false;

    /** CX 实弹修正（2026-12-07）：JSON 路径 COMPLETED 重放轮的 trace 路径标记（TraceAspect 据此不落 trace）。 */
    public static final String REPLAY_PATH_MARK = "replay";

    /** T-5c：子代理结果台账（optional 注入，null=零决策零注入） */
    private com.travel.domain.memory.SupervisorResultLedger supervisorResultLedger;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSupervisorResultLedger(
            com.travel.domain.memory.SupervisorResultLedger supervisorResultLedger) {
        this.supervisorResultLedger = supervisorResultLedger;
    }
    /** T-5c：三路决策结果（decision=seeded|full-rerun|stale-skipped；seed 仅 seeded 非空）。 */
    record ResumeDecision(String decision, java.util.Map<String, String> seed) {
    }

        /** BW-15：委托桥（conflictAnswerGuidance 已迁协调器——测试锚 ChatServiceImpl.conflictAnswerGuidance 保形）。 */
    static String conflictAnswerGuidance(String preferred, String anchored) {
        return StreamOrchestrationCoordinator.conflictAnswerGuidance(preferred, anchored);
    }

/**
     * T-5c：三路决策纯函数——断点不在=stale-skipped（非重试轮，不注入）；
     * 断点在+台账空=full-rerun（冻结上下文整图重跑=现状行为）；断点在+台账非空=seeded。
     * 包级 static=单测直连（BW-15：协调器同包回引本面——测试锚 ChatServiceImpl.decideResume 保形）。
     */
    static ResumeDecision decideResume(boolean breakpointPresent,
                                       java.util.Map<String, String> loaded) {
        if (!breakpointPresent) {
            return new ResumeDecision("stale-skipped", null);
        }
        if (loaded == null || loaded.isEmpty()) {
            return new ResumeDecision("full-rerun", null);
        }
        return new ResumeDecision("seeded", loaded);
    }

    /** BW-15：编排协调器（runStreamInternal 编排骨架+取消/断点外查循环+恢复收尾流）——
     *  字段注入=构造面零扰动（13 处测试直构保护；本类 setter 注入先例 setInferredStylePort）。 */
    @org.springframework.beans.factory.annotation.Autowired
    private StreamOrchestrationCoordinator streamOrchestrationCoordinator;

    /** CV-F7b（op3 影子 Bean，#80）：容器注入优先（@Autowired setter）；直构回落手 new=
     *  ensureCoordinator 既有惰性面。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setStreamOrchestrationCoordinatorShadow(
            StreamOrchestrationCoordinator coordinator) {
        this.streamOrchestrationCoordinator = coordinator;
    }
    /** MI-4：trace 门面（可选注入；缺省时 recordRoutedModel 降级为 modelRouteTracker 直连——观测通道不阻断业务）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.agentic.framework.trace.core.TraceGateway traceGateway;
    /** MI-4：轮次取消链状态机（可选注入；缺省时跳过接线断言）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.agentic.framework.stream.cancellation.CancellationTurnStateMachine stateMachine;

    /** AC-3a：画像采集门面（AB-5 增量面拆出，optional 注入；null=未注入零采集，同 flag 关等价）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ProfileCollector profileCollector;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setProfileCollector(ProfileCollector profileCollector) {
        this.profileCollector = profileCollector;
    }

    /** AB-5c：测试直连兼容面（AC-3a 起委托 ProfileCollector；缺省懒建仅测试路径触达，生产走 Spring 注入）。 */
    void setProfileSlotCollector(boolean enabled,
                                 com.travel.memory.longterm.ProfileSlotPort port) {
        if (profileCollector == null) {
            profileCollector = new ProfileCollector();
        }
        profileCollector.setProfileSlotCollector(enabled, port);
    }

    /**
     * 创建会话
     * <p>Z-4b：方法体迁出至 {@link ChatSessionQueryService}（公共 API 签名零变）。</p>
     */
    public String createSession(Long userId, String title) {
        return session.chatSessionQueryService.createSession(userId, title);
    }

    /**
     * 获取会话历史
     
 M21-2 SEC-02-03 止血：历史读取前先校验会话归属（40404 不存在 / 40306 非本人）。
     * <p>Z-4b：方法体迁出至 {@link ChatSessionQueryService}（公共 API 签名零变）。</p> */
    public List<ChatMessage> getHistory(Long userId, String sessionId) {
        return session.chatSessionQueryService.getHistory(userId, sessionId);
    }

    /** Z-4c：sendMessage 主方法（参数对象收敛；真实体自六参版逐字搬运，参数访问机械替换）。 */
    public ChatResponseDTO sendMessage(ChatTurnRequest req) {
        String sessionId = req.sessionId();
        ChatStreamExecutor.ChatStreamPrepared prepared =
                prepareStream(req);
        if (prepared.replay()) {
            // 命中 COMPLETED：直接重放，不落任何库（豁免会话状态校验——已归档会话也应可重放）
            // CX 实弹修正（2026-12-07）：重放轮零模型调用——trace 路径打 replay 标，TraceAspect 据此不落 trace
            // （流式路径的重放在进入 runStream 前已短路=零 trace；JSON 路径此前落一条 0 token/SUCCESS 空行）
            if (com.agentic.framework.trace.core.TraceContext.active()) {
                com.agentic.framework.trace.core.TraceContext.current().addPath(REPLAY_PATH_MARK);
            }
            return ChatResponseDTO.builder()
                    .sessionId(sessionId)
                    .response(prepared.gate().replayResponse())
                    .tokens(prepared.gate().replayTokens() == null ? 0 : prepared.gate().replayTokens())
                    .build();
        }
        ChatStreamExecutor.ChatStreamResult result =
                runStream(prepared, ChatProgressListener.NOOP);
        return ChatResponseDTO.builder()
                .sessionId(sessionId)
                .response(result.response())
                .tokens((int) result.aiTokens())
                .sessionTitle(result.sessionTitle())
                // T-2：JSON 路径 itineraryId 透传（规划/REFINE 回写成功轮非空；replay 分支不填=null 保持）
                .itineraryId(extractItineraryId(result.doneExtras()))
                // AW-3：JSON 路径 preferenceSync 透传（BW-13：与 SSE done 帧同源=doneExtras 内 Map）
                .preferenceSync(result.doneExtras() == null ? null
                        : (java.util.Map<String, Object>) result.doneExtras().get("preferenceSync"))
                .build();
    }


    /**
     * M6：流式发送的准备阶段（步骤 1~2 + 标题联动），与 JSON 路径共用。
     *
     * <p>包含：40101/40306/40404 校验、Guard 注入检测、beginTurn 幂等门禁、
     * ARCHIVED 40902、用户消息追加、首条消息标题联动。</p>
     */
    @Override
    public ChatStreamExecutor.ChatStreamPrepared prepareStream(
            Long userId, String sessionId, String message, String clientMessageId, String model) {
        // M23（E1）：旧五参委托六参（锚定空集）——既有调用点零破坏
        return prepareStream(ChatTurnRequest.of(userId, sessionId, message, clientMessageId, model, java.util.List.of()));
    }

    /** M23（E1）：六参实现委托七参（无偏好）——既有调用点零破坏。 */
    @Override
    public ChatStreamExecutor.ChatStreamPrepared prepareStream(
            Long userId, String sessionId, String message, String clientMessageId, String model,
            java.util.List<Long> anchorIds) {
        return prepareStream(ChatTurnRequest.of(userId, sessionId, message, clientMessageId, model, anchorIds));
    }

    /**
     * M23b/M28-17：七参实现——偏好标签经 prepared 贯穿 runStream。
     *
     * <p>M28-17 定案：此前 ChatService 只实现六参，接口的七参 default 方法
     * 委托六参时<b>静默丢弃 preferences</b>，prepared.preferences() 恒 null——
     * 两端控制器（MVC/webflux，M28-12）的透传全部白接，图流输入永远没有
     * 【本轮偏好约束】段（2026-09-08 浏览器抓包 body 携带 preferences 而
     * 日志"(未携带)"的实证断点）。</p>
     */
    @Override
    public ChatStreamExecutor.ChatStreamPrepared prepareStream(
            Long userId, String sessionId, String message, String clientMessageId, String model,
            java.util.List<Long> anchorIds,
            java.util.Map<String, Object> preferences) {
        return prepareStream(new ChatTurnRequest(userId, sessionId, message,
                clientMessageId, model, anchorIds, ChatTurnRequest.preferencesFromMap(preferences)));
    }

    /**
     * Z-4c：prepareStream 主方法（参数对象收敛；真实体自七参版逐字搬运，参数访问机械替换）。
     *
     * <p>M23b/M28-17：偏好标签经 prepared 贯穿 runStream——M28-17 定案：此前 preferences
     * 被静默丢弃致图流输入永远没有【本轮偏好约束】段，本主方法保持七参语义单点。</p>
     
 BJ-13a：流准备协作类（门面字段懒建；依赖=门面既有注入通道，可选件 per-call 传入）。 */
    private StreamPreparer streamPreparer;

    /** CV-F7b（op3 影子 Bean）：容器注入优先；直构回落 streamPreparer() 手 new。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setStreamPreparerShadow(StreamPreparer preparer) {
        this.streamPreparer = preparer;
    }

    @org.springframework.beans.factory.annotation.Autowired
    private com.travel.domain.pipeline.ChatPipelineOrchestrator pipelineOrchestrator;// CX-H10：必需（旧串调分支已删）

    /** CS-C1：用户级配额服务（可选字段注入；直构/受限上下文 null=配额面 fail-open）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.travel.domain.service.quota.UserQuotaService userQuotaService;

    private StreamPreparer streamPreparer() {
        if (streamPreparer == null) {
            streamPreparer = new StreamPreparer(pipeline.chatGuardStep, pipeline.chatPersistenceStep, session.sessionGuardProps,
                    session.titleProps, session.sessionStorePort, session.breakpointStore, session.cancellationRegistry,
                    session.cancellationBroadcaster, insight.modelRegistry, pipelineOrchestrator, userQuotaService);
        }
        return streamPreparer;
    }

    /** Z-4c：prepareStream 主方法（BJ-13a 委托 StreamPreparer 协作类；语义逐字等价）。 */
    public ChatStreamExecutor.ChatStreamPrepared prepareStream(ChatTurnRequest req) {
        return streamPreparer().prepare(req, profileCollector,
                resumeLedgerEnabled ? supervisorResultLedger : null);
    }

    /** BJ-13a 存档：迁出前收敛体（仅存档不调用；下一版本清理）。 */

    /**
     * M6-36：中断在途轮次（PENDING → FAILED + Redis 中断标记）。
     *
     * <p>断点快照由 runStream 在路由前写入；若中断发生时尚未写入（步骤 3~7），
     * 重试将按 FAILED 语义整体重跑。</p>
     * <p>Z-4a：方法体迁出至 {@link TurnLifecycleService}（公共 API 签名零变）。</p>
     */
    public String interruptTurn(Long userId, String sessionId, String clientMessageId) {
        return session.turnLifecycleService.interruptTurn(userId, sessionId, clientMessageId);   // CX-B3（F-6）
    }

    /**
     * M6-36：清除断点（用户发新消息时前端调用；prepareStream 侧另有双保险）。
     * <p>Z-4a：方法体迁出至 {@link TurnLifecycleService}（公共 API 签名零变）。</p>
     */
    public void clearBreakpoint(Long userId, String sessionId, String clientMessageId) {
        session.turnLifecycleService.clearBreakpoint(userId, sessionId, clientMessageId);
    }

    /**
     * M6-42：查询轮次状态（前端刷新后恢复重试入口）。
     *
     * <p>resumable = INTERRUPTED 且断点快照仍存在（Redis 30min TTL 窗口内）；
     * 新消息已把旧轮次置 FAILED，故返回 FAILED 时前端不显示重试。</p>
     * <p>Z-4a：方法体迁出至 {@link TurnLifecycleService}（结果 record 留守=公共 FQN 零变）。</p>
     */
    public TurnStatusResult getTurnStatus(Long userId, String sessionId, String clientMessageId) {
        return session.turnLifecycleService.getTurnStatus(userId, sessionId, clientMessageId);
    }

    /**
     * M6-47：会话最近可恢复中断轮次（刷新/重进会话恢复重试入口）。
     *
     * <p>浏览器刷新/关闭页面时前端不会执行 handleStop（localStorage 无 key），
     * 因此刷新恢复不能依赖前端本地状态——由后端按"INTERRUPTED + 断点存在"
     * 权威查询，前端进入会话时直接获取。</p>
     * <p>Z-4a：方法体迁出至 {@link TurnLifecycleService}（结果 record 留守=公共 FQN 零变）。</p>
     */
    public LatestInterruptedTurn getLatestInterruptedTurn(Long userId, String sessionId) {
        return session.turnLifecycleService.getLatestInterruptedTurn(userId, sessionId);
    }

    /**
     * M6：流式发送的执行阶段（步骤 3~9），通过 listener 输出思考与响应就绪事件。
     *
     * <p>与旧路径共用同一批步骤组件，异常时幂等记录置 FAILED（M4-3 语义不变）。</p>
     */
    @Override
    public ChatStreamExecutor.ChatStreamResult runStream(
            ChatStreamExecutor.ChatStreamPrepared prepared, ChatProgressListener listener) {
        // M8-9j：可观测性——请求级模型在流式入口的真实值（前端是否携带模型的关键证据）
        log.info("[ChatModel] 请求模型: sessionId={}, key={}, model={}",
                prepared.sessionId(), prepared.clientMessageId(), prepared.model());
        return ModelRoutingContext.runWith(prepared.model(), () -> {
            // CX 实弹修正（2026-12-07）：请求带了模型=本轮 trace 按请求模型归因（直答与图流两条路径同口径）
            applyRequestModelToTrace(prepared.model());
            try {
                ensureCoordinator();
                ChatStreamExecutor.ChatStreamResult result = streamOrchestrationCoordinator.runStreamInternal(prepared, listener);
                // AB-5c-2：模型×时段使用采集（成功轮；异常轮无 tokens 不计）——守卫同 5c-1，fail-open
                collectModelUsage(prepared, result);
                return result;
            } finally {
                // M8-9j：异常（如额度 403）也必须记录实际路由模型——
                // 否则 t_agent_trace.model_name 停留在默认值，无法区分“请求未带模型”
                // 与“带了模型但路由失败”
                recordRoutedModel();
            }
        });
    }

    /**
     * AB-5c-2：模型×时段使用采集（AC-3a 起薄委托 {@link ProfileCollector#collectModelUsage}
     * ——语义/javadoc 随门面迁移；既有测试与 runStream 调用点零 diff）。
     */
    public void collectModelUsage(ChatStreamExecutor.ChatStreamPrepared prepared,
                           ChatStreamExecutor.ChatStreamResult result) {
        if (profileCollector != null) {
            profileCollector.collectModelUsage(prepared, result);
        }
    }

    /** BW-15：编排协调器惰性自举（直构测试路径零 Spring 装配也可用；Spring 装配后由容器覆盖字段）。
     *  CM-A6：直构后以本类既有 @Value 字段赋开关=与 bean 路径读同一 yml 键（单一事实源）。 */
    private void ensureCoordinator() {
        if (streamOrchestrationCoordinator == null) {
            streamOrchestrationCoordinator = new StreamOrchestrationCoordinator(
                    pipeline.chatPersistenceStep, session.breakpointStore, insight.memoryFacade, pipeline.chatRoutingStep,
                    pipeline.chatAnchorPolicy, insight.itineraryBriefPort, session.cancellationRegistry, stateMachine,
                    pipeline.chatKnowledgeStep, pipeline.chatIntentStep, pipeline.chatMemoryStep, pipeline.detourIsolationProperties,
                    pipeline.detourWordMatcher, pipeline.preferenceSectionRenderer, pipeline.chatPreferenceStep,
                    pipeline.chatBudgetStep, pipeline.attentionFocusResolver,
                    supervisorResultLedger, pipelineOrchestrator);
            streamOrchestrationCoordinator.setResumeLedgerEnabled(resumeLedgerEnabled);
        }
    }

    /** MI-4：取消链状态接线断言（非法迁移抛 IllegalStateException → 上报；可选注入，缺省跳过）。 */
    private void assertTurnTransition(CancellationState from, CancellationState to) {
        if (stateMachine != null) {
            stateMachine.assertTransition(from, to);
        }
    }

    /** CX 实弹修正（2026-12-07）：请求级模型（前端模型选择器）写入本轮 trace 的模型名。
     *  此前 trace 模型名在切面入口预填注册表默认主模型，而实际路由模型走 requestId 侧信道、仅在模型名为空时回填
     *  （AgentTraceCollector.end）——侧信道值永远用不上：实弹 DeepSeek 跑了上百轮，t_agent_trace 里 0 行记到 deepseek-chat，
     *  看板"模型×状态/模型×耗时/Token 趋势"全部错记到默认模型。包级可见=单测直连。 */
    static void applyRequestModelToTrace(String requestModel) {
        if (requestModel == null || requestModel.isBlank() || !TraceContext.active()) {
            return;
        }
        TraceContext.Holder holder = TraceContext.current();
        if (holder != null && holder.trace != null) {
            holder.trace.setModelName(requestModel.trim());
        }
    }

    /** M7：direct 路径在同一线程完成路由，把实际模型写入追溯（图流路径由拦截器记录）。
     *  MI-4：本方法收编至 trace/TraceGateway（本类保留可选委托调用，缺省时降级 modelRouteTracker 直连——观测通道不阻断业务）。 */
    private void recordRoutedModel() {
        if (traceGateway != null) {
            traceGateway.recordRoutedModel();
            return;
        }
        String routed = ModelRoutingContext.routed();
        if (routed == null || !TraceContext.active()) {
            return;
        }
        insight.modelRouteTracker.record(TraceContext.current().requestId, routed);
    }


    /** 异常链中是否存在 InterruptedException（含 Lettuce RedisCommandInterruptedException）。 */
    private static boolean isInterruptedCause(Throwable e) {
        Throwable cur = e;
        int depth = 0;
        while (cur != null && depth < 16) {
            if (cur instanceof InterruptedException
                    || cur instanceof RedisCommandInterruptedException) {
                return true;
            }
            cur = cur.getCause();
            depth++;
        }
        return false;
    }

    /**
     * M8-9h/M8-9i：识别模型额度不足异常。
     * 实现收敛到 {@link ModelQuotaExceptionSupport}，供 ChatRoutingStep 与
     * ChatService 共用（此处保留薄封装以兼容既有测试与调用点）。
     */
    static boolean isModelQuotaExceeded(Throwable e) {
        return ModelQuotaExceptionSupport.isModelQuotaExceeded(e);
    }

    /** M8-9m：统一额度失败判定（含短路场景的无 cause 40303）。 */
    static boolean isQuotaFailure(Throwable e) {
        return ModelQuotaExceptionSupport.isQuotaFailure(e);
    }

    /**
     * M8-9h：组装模型额度不足提示——动态携带模型名，前端无需为每个模型写死文案；
     * 模型名未知时退回通用错误文案。
     */
    static String buildModelQuotaMessage(String model) {
        if (model != null && !model.isBlank()) {
            return "模型 " + model + " 额度不足：请切换其他模型，或在控制台充值/关闭“仅免费额度”后重试";
        }
        return ErrorCode.MODEL_QUOTA_EXCEEDED.message();
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> castSessionHits(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object o : list) {
            if (o instanceof Map<?, ?> m) {
                Map<String, Object> map = new LinkedHashMap<>();
                m.forEach((k, v) -> map.put(String.valueOf(k), v));
                result.add(map);
            }
        }
        return result;
    }

    /**
     * 获取用户活跃会话列表
     */
    public List<ChatSession> listSessions(Long userId) {
        return session.sessionStorePort.listActiveByUserId(userId);
    }

    /**
     * M5-1：更新会话标题（前端双击编辑；归档会话也可改标题——只读历史仍展示）。
     */
    public void updateTitle(Long userId, String sessionId, String title) {
        requireOwnedSession(userId, sessionId);
        session.chatTurnTitlePolicy.updateTitle(session.sessionStorePort, sessionId, title);
    }

    /** M5-1：基于首条用户消息生成会话标题（不引 LLM：短全量、长截断） */
    static String buildSessionTitle(String message, int maxLength) {
        return ChatTurnTitlePolicy.buildSessionTitle(message, maxLength);
    }

    /**
     * M4-4/P1-1：关闭会话（显式触发；禁止前端 beforeunload 调用——刷新会误归档）。
     *
     * <p>幂等：已 ARCHIVED 直接返回；条件更新 ACTIVE→ARCHIVED 防并发双关；
     * 归档后同步尽力收口（超时/失败转隐式待办，启动补偿/空闲扫描兜底）。
     * history 查询不受归档影响（只读）。</p>
     * <p>Z-4b：方法体迁出至 {@link ChatSessionQueryService}（结果 record 留守=公共 FQN 零变）。</p>
     */
    public CloseSessionResult closeSession(Long userId, String sessionId) {
        return session.chatSessionQueryService.closeSession(userId, sessionId);
    }

    /**
     * M6-56/T4：会话存在 + 归属校验收敛（40101 / 40404 / 40306）。
     */
    private ChatSession requireOwnedSession(Long userId, String sessionId) {
        // CV-H6④：守卫单点收敛（原四副本逐字同体 private 面委托 SessionOwnership）
        return SessionOwnership.requireOwnedSession(pipeline.chatPersistenceStep, userId, sessionId);
    }

    /** CN-F1：doneExtras("itineraryId") 抽取（DoneKeys 常量单源；null/缺键=null 兼容）。 */
    private static Long extractItineraryId(java.util.Map<String, Object> doneExtras) {
        Object v = doneExtras == null ? null : doneExtras.get(com.travel.domain.agent.support.DoneKeys.ITINERARY_ID);
        return v instanceof Number n ? n.longValue() : null;
    }

    /** 域协作对象：编排管线各步与偏好/焦点/DETOUR 门面。 */
    private final PipelineDeps pipeline;
    /** 域协作对象：会话/轮次生命周期件。 */
    private final SessionDeps session;
    /** 域协作对象：模型路由观测与记忆门面端口。 */
    private final InsightDeps insight;

    /** CV 审计（R-4 余面②）：显式构造器——参数列表与 Lombok @RequiredArgsConstructor 生成的逐位相同
     *  （final 无初值字段按声明序，25 参）；方法体内组装三个协作对象。 */
    public ChatServiceImpl(
            SessionStorePort sessionStorePort,
            ChatGuardStep chatGuardStep,
            ChatPersistenceStep chatPersistenceStep,
            ChatPreferenceStep chatPreferenceStep,
            ChatKnowledgeStep chatKnowledgeStep,
            ChatIntentStep chatIntentStep,
            ChatMemoryStep chatMemoryStep,
            ChatBudgetStep chatBudgetStep,
            ChatRoutingStep chatRoutingStep,
            ChatSessionGuardProperties sessionGuardProps,
            ChatTitleProperties titleProps,
            SessionFinalizer sessionFinalizer,
            ChatBreakpointStore breakpointStore,
            TurnCancellationRegistry cancellationRegistry,
            TurnCancellationBroadcaster cancellationBroadcaster,
            ModelRegistry modelRegistry,
            ModelRouteTracker modelRouteTracker,
            com.travel.memory.facade.MemoryFacade memoryFacade,
            com.travel.memory.anchor.ItineraryBriefPort itineraryBriefPort,
            com.travel.domain.memory.preference.PreferenceSectionRenderer preferenceSectionRenderer,
            com.travel.domain.memory.focus.AttentionFocusResolver attentionFocusResolver,
            com.travel.domain.memory.focus.DetourWordMatcher detourWordMatcher,
            com.travel.domain.config.DetourIsolationProperties detourIsolationProperties,
            TurnLifecycleService turnLifecycleService,
            ChatSessionQueryService chatSessionQueryService) {
        this.pipeline = new PipelineDeps(chatGuardStep, chatPersistenceStep, chatPreferenceStep, chatKnowledgeStep, chatIntentStep, chatMemoryStep, chatBudgetStep, chatRoutingStep, preferenceSectionRenderer, attentionFocusResolver, detourWordMatcher, detourIsolationProperties);
        this.session = new SessionDeps(sessionStorePort, sessionGuardProps, titleProps, sessionFinalizer, breakpointStore, cancellationRegistry, cancellationBroadcaster, turnLifecycleService, chatSessionQueryService);
        this.insight = new InsightDeps(modelRegistry, modelRouteTracker, memoryFacade, itineraryBriefPort);
    }

    /** CV 审计（R-4 余面②）：编排管线域：各步 + 偏好段渲染/焦点判定/DETOUR 门面/偏好日志/锚定策略（声明与注释自原字段整体迁入，行内初始化件随迁）。 */
    private static final class PipelineDeps {
        // F85 第二步：入口意图分类（PLANNING/REFINE/RECALL/PROFILE/CHAT/FUNCTIONAL）
        // M3-10：步骤 1 安全防护收敛到 ChatGuardStep（MessagePipeline 切片）
        private final ChatGuardStep chatGuardStep;
        // M3-11：步骤 2 持久化（会话校验 + 用户消息落库）收敛到 ChatPersistenceStep
        private final ChatPersistenceStep chatPersistenceStep;
        // M3-12：步骤 3 偏好（确定性偏好保存）收敛到 ChatPreferenceStep
        private final ChatPreferenceStep chatPreferenceStep;
        // M3-13：步骤 4 知识（切片+异步写入）收敛到 ChatKnowledgeStep
        private final ChatKnowledgeStep chatKnowledgeStep;
        // M3-14：步骤 5 意图（分类+追溯填充）收敛到 ChatIntentStep
        private final ChatIntentStep chatIntentStep;
        // M3-15：步骤 6 记忆（画像+历史/摘要组装）收敛到 ChatMemoryStep
        private final ChatMemoryStep chatMemoryStep;
        // M3-16：步骤 7 预算（检索注入+组装+四档预算兜底）收敛到 ChatBudgetStep
        private final ChatBudgetStep chatBudgetStep;
        // M3-17：步骤 8 路由（意图分派 recall/direct/supervisor）收敛到 ChatRoutingStep
        private final ChatRoutingStep chatRoutingStep;
        /** M23b（E4）：偏好段渲染器（确定性；含目的地冲突提示行）。 */
        private final com.travel.domain.memory.preference.PreferenceSectionRenderer preferenceSectionRenderer;
        /** M23b（E3）：注意力焦点判定器（观测模式：仅日志，不隔离）。 */
        private final com.travel.domain.memory.focus.AttentionFocusResolver attentionFocusResolver;
        /** M24（E3）：DETOUR 词表匹配器（意图无关预判，供写通道闸门）。 */
        private final com.travel.domain.memory.focus.DetourWordMatcher detourWordMatcher;
        /** M24（E3）：三闸门隔离配置（默认关；D-V8-4 观测期达标后开启）。 */
        private final com.travel.domain.config.DetourIsolationProperties detourIsolationProperties;
        /** R4.1：偏好观测日志摘要（preferenceSummary 方法体原样迁出至 ChatPreferenceLogSupport，文案零变更；行内初始化保持既有直构签名不变）。 */
        private final ChatPreferenceLogSupport chatPreferenceLogSupport = new ChatPreferenceLogSupport();
        /** R4.2：锚定策略（自动锚定判定+锚定持久化薄封装迁出至 ChatAnchorPolicy；行内初始化保持既有直构签名不变）。 */
        private final ChatAnchorPolicy chatAnchorPolicy = new ChatAnchorPolicy();

        PipelineDeps(ChatGuardStep chatGuardStep, ChatPersistenceStep chatPersistenceStep, ChatPreferenceStep chatPreferenceStep, ChatKnowledgeStep chatKnowledgeStep, ChatIntentStep chatIntentStep, ChatMemoryStep chatMemoryStep, ChatBudgetStep chatBudgetStep, ChatRoutingStep chatRoutingStep, com.travel.domain.memory.preference.PreferenceSectionRenderer preferenceSectionRenderer, com.travel.domain.memory.focus.AttentionFocusResolver attentionFocusResolver, com.travel.domain.memory.focus.DetourWordMatcher detourWordMatcher, com.travel.domain.config.DetourIsolationProperties detourIsolationProperties) {
            this.chatGuardStep = chatGuardStep;
            this.chatPersistenceStep = chatPersistenceStep;
            this.chatPreferenceStep = chatPreferenceStep;
            this.chatKnowledgeStep = chatKnowledgeStep;
            this.chatIntentStep = chatIntentStep;
            this.chatMemoryStep = chatMemoryStep;
            this.chatBudgetStep = chatBudgetStep;
            this.chatRoutingStep = chatRoutingStep;
            this.preferenceSectionRenderer = preferenceSectionRenderer;
            this.attentionFocusResolver = attentionFocusResolver;
            this.detourWordMatcher = detourWordMatcher;
            this.detourIsolationProperties = detourIsolationProperties;
        }
    }

    /** CV 审计（R-4 余面②）：会话与轮次域：持久化端口、断点、取消登记/广播、守卫与标题配置、收口器、生命周期与查询委托、标题策略/门禁装配（整体迁入）。 */
    private static final class SessionDeps {
        // F67/B3-1：会话/消息持久化收口到 SessionStorePort，业务不再直连 Mapper
        private final SessionStorePort sessionStorePort;
        // M4-4：会话状态守卫（ARCHIVED 拒写开关）
        private final ChatSessionGuardProperties sessionGuardProps;
        // M5-1：会话标题生成配置（首条消息标题长度上限）
        private final ChatTitleProperties titleProps;
        // M4-4：会话收口器（close 后全量重算摘要，隐式待办+启动补偿）
        private final SessionFinalizer sessionFinalizer;
        // M6-36：轮次中断标记与断点快照（Redis 临时态）
        private final ChatBreakpointStore breakpointStore;
        // M6-40：在途轮次取消登记表（内存，key=clientMessageId）
        private final TurnCancellationRegistry cancellationRegistry;
        // M6-44：跨实例取消广播（Redis Pub/Sub 推送加速；权威仍为 DB + Redis 标记）
        private final TurnCancellationBroadcaster cancellationBroadcaster;
        /** Z-4a：轮次生命周期（中断/清除断点/状态/最近可恢复轮次迁出至 TurnLifecycleService；末位字段=委托构造参数追加在尾部，既有构造调用点位置零移）。 */
        private final TurnLifecycleService turnLifecycleService;
        /** Z-4b：会话查询/生命周期（建会话/历史/关会话迁出至 ChatSessionQueryService；继续尾部追加）。 */
        private final ChatSessionQueryService chatSessionQueryService;
        /** MI-1：标题策略（首条消息标题联动+标题生成/更新迁出至 ChatTurnTitlePolicy；行内初始化保持既有直构签名不变）。 */
        private final ChatTurnTitlePolicy chatTurnTitlePolicy = new ChatTurnTitlePolicy();
        /** MI-1：门禁装配（ARCHIVED 拒写/追加决策/断点清理+在途终止/模型校验迁出至 ChatGateSupport；行内初始化保持既有直构签名不变）。 */
        private final ChatGateSupport chatGateSupport = new ChatGateSupport();

        SessionDeps(SessionStorePort sessionStorePort, ChatSessionGuardProperties sessionGuardProps, ChatTitleProperties titleProps, SessionFinalizer sessionFinalizer, ChatBreakpointStore breakpointStore, TurnCancellationRegistry cancellationRegistry, TurnCancellationBroadcaster cancellationBroadcaster, TurnLifecycleService turnLifecycleService, ChatSessionQueryService chatSessionQueryService) {
            this.sessionStorePort = sessionStorePort;
            this.sessionGuardProps = sessionGuardProps;
            this.titleProps = titleProps;
            this.sessionFinalizer = sessionFinalizer;
            this.breakpointStore = breakpointStore;
            this.cancellationRegistry = cancellationRegistry;
            this.cancellationBroadcaster = cancellationBroadcaster;
            this.turnLifecycleService = turnLifecycleService;
            this.chatSessionQueryService = chatSessionQueryService;
        }
    }

    /** CV 审计（R-4 余面②）：观测域：模型注册表与路由追溯、记忆门面、行程简报端口（整体迁入）。 */
    private static final class InsightDeps {
        // M7：模型注册表（D6：请求级 model 入口快速失败校验）
        private final ModelRegistry modelRegistry;
        // M7：实际路由模型追溯记录（direct 路径由 runStream 包裹捕获；HC-5 起为 TraceGateway 缺省时的降级直连）
        private final ModelRouteTracker modelRouteTracker;
        /** M23（E1）：锚定存储（brief 渲染 + 会话锚定集合）——MM-1a.4 收编改走记忆门面。 */
        private final com.travel.memory.facade.MemoryFacade memoryFacade;
        private final com.travel.memory.anchor.ItineraryBriefPort itineraryBriefPort;

        InsightDeps(ModelRegistry modelRegistry, ModelRouteTracker modelRouteTracker, com.travel.memory.facade.MemoryFacade memoryFacade, com.travel.memory.anchor.ItineraryBriefPort itineraryBriefPort) {
            this.modelRegistry = modelRegistry;
            this.modelRouteTracker = modelRouteTracker;
            this.memoryFacade = memoryFacade;
            this.itineraryBriefPort = itineraryBriefPort;
        }
    }
}
