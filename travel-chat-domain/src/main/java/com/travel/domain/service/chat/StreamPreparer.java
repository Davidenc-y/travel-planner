package com.travel.domain.service.chat;

import com.travel.common.entity.chat.ChatSession;
import com.travel.common.exception.BusinessException;
import com.travel.common.exception.ErrorCode;
import com.travel.domain.memory.SupervisorResultLedger;
import com.travel.domain.pipeline.ChatGuardStep;
import com.travel.domain.pipeline.ChatPersistenceStep;
import com.travel.domain.service.profile.ProfileCollector;
import com.travel.domain.service.support.ChatGateSupport;
import com.travel.domain.service.chat.ChatTurnTitlePolicy;

import com.agentic.framework.gateway.core.ModelRegistry;
import com.agentic.framework.memory.pipeline.ChatBreakpointStore;
import com.agentic.framework.stream.service.cancellation.TurnGate;
import com.agentic.framework.memory.pipeline.ChatSessionGuardProperties;
import com.agentic.framework.memory.pipeline.ChatTitleProperties;
import com.agentic.framework.memory.sessionstore.SessionStorePort;
import com.agentic.framework.stream.service.cancellation.TurnCancellationRegistry;
import com.agentic.framework.stream.service.executor.ChatStreamExecutor;
import com.agentic.framework.workflow.cancellation.TurnCancellationBroadcaster;

/**
 * BJ-13a：流准备协作类（方案 BJ-13 四协作体之一）——prepareStream 主方法体
 * 自 ChatServiceImpl 门面迁入（Z-4c 望远镜收敛语义原样；调用方零改动）。
 *
 * <p>依赖经门面字段传入（门面懒建本类，可选件 profileCollector/恢复台账 per-call
 * 传入=门面 optional 注入通道原样保留）。会话管理协作体=既有 ChatSessionQueryService
 * （Z-4b，方案名 SessionCoordinator 差异=勘案披露不重命名）；轮次编排/中断状态
 * （ChatTurnOrchestrator/InterruptStateHolder）=BJ-13b 后半段。</p>
 */
public class StreamPreparer {

    private final ChatGuardStep chatGuardStep;
    private final ChatPersistenceStep chatPersistenceStep;
    private final ChatSessionGuardProperties sessionGuardProps;
    private final ChatTitleProperties titleProps;
    private final SessionStorePort sessionStorePort;
    private final ChatBreakpointStore breakpointStore;
    private final TurnCancellationRegistry cancellationRegistry;
    private final TurnCancellationBroadcaster cancellationBroadcaster;
    private final ModelRegistry modelRegistry;
    private final ChatGateSupport chatGateSupport = new ChatGateSupport();
    private final ChatTurnTitlePolicy chatTurnTitlePolicy = new ChatTurnTitlePolicy();

    public StreamPreparer(ChatGuardStep chatGuardStep,
                          ChatPersistenceStep chatPersistenceStep,
                          ChatSessionGuardProperties sessionGuardProps,
                          ChatTitleProperties titleProps,
                          SessionStorePort sessionStorePort,
                          ChatBreakpointStore breakpointStore,
                          TurnCancellationRegistry cancellationRegistry,
                          TurnCancellationBroadcaster cancellationBroadcaster,
                          ModelRegistry modelRegistry) {
        this.chatGuardStep = chatGuardStep;
        this.chatPersistenceStep = chatPersistenceStep;
        this.sessionGuardProps = sessionGuardProps;
        this.titleProps = titleProps;
        this.sessionStorePort = sessionStorePort;
        this.breakpointStore = breakpointStore;
        this.cancellationRegistry = cancellationRegistry;
        this.cancellationBroadcaster = cancellationBroadcaster;
        this.modelRegistry = modelRegistry;
    }

    /** M6-56/T4：会话存在 + 归属校验收敛（40101 / 40404 / 40302）——自门面逐字迁移。 */
    private ChatSession requireOwnedSession(Long userId, String sessionId) {
        if (userId == null || userId <= 0) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED.code(), ErrorCode.UNAUTHORIZED.message());
        }
        ChatSession session = chatPersistenceStep.requireSession(sessionId);
        if (!userId.equals(session.getUserId())) {
            throw new BusinessException(ErrorCode.SESSION_ACCESS_DENIED.code(),
                    ErrorCode.SESSION_ACCESS_DENIED.message());
        }
        return session;
    }

    /**
     * Z-4c：prepareStream 主方法（参数对象收敛；真实体自七参版逐字搬运）。
     *
     * @param profileCollector   门面 optional 画像采集器（null=未注入零采集）
     * @param resumeLedgerOrNull 门面 T-5c 台账（resumeLedgerEnabled=false 时传 null）
     */
    public ChatStreamExecutor.ChatStreamPrepared prepare(ChatTurnRequest req,
                                                         ProfileCollector profileCollector,
                                                         SupervisorResultLedger resumeLedgerOrNull) {
        java.util.List<Long> anchorIds = req.anchorIds() == null
                ? java.util.List.of() : req.anchorIds();
        // F52：防御脏 userId（兜底 0 会导致 user_id=0 画像/会话）。
        if (req.userId() == null || req.userId() <= 0) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED.code(), ErrorCode.UNAUTHORIZED.message());
        }
        // M7 D6：请求级 model 必须在注册表且 selectable，否则入口快速失败
        chatGateSupport.validateModel(modelRegistry, req.model());
        // F90：调用前安全防护（Prompt 注入检测）→ MessagePipeline 步骤 1
        chatGuardStep.check(req.userId(), req.message());
        // M3-11：步骤 2 持久化（会话校验 + 用户消息落库）
        ChatSession session = requireOwnedSession(req.userId(), req.sessionId());
        // AB-5c/AC-3a：时段画像采集委托 ProfileCollector（sendMessage/prepareStream 全重载
        // 汇于本方法每轮一次；E-33 默认关/fail-open 语义随门面保留；未注入=null 零采集）
        if (profileCollector != null) {
            profileCollector.collectSlotUsage(req.userId());
        }
        // M4-3：幂等门禁（在用户消息落库之前；未命中时用户消息已在门禁事务内追加）
        TurnGate gate = chatPersistenceStep.beginTurn(
                req.sessionId(), req.userId(), req.clientMessageId(), req.message());
        String updatedSessionTitle = null;
        if (gate.proceed()) {
            chatGateSupport.enforceTurnEntry(sessionGuardProps, session, gate,
                    chatPersistenceStep, req.sessionId(), req.message());
            updatedSessionTitle = chatTurnTitlePolicy.firstMessageTitle(
                    sessionStorePort, titleProps, req.sessionId(), req.message());
            chatGateSupport.clearBreakpointsAndTerminate(gate, breakpointStore, chatPersistenceStep,
                    cancellationRegistry, cancellationBroadcaster, req.sessionId(), req.clientMessageId(),
                    resumeLedgerOrNull);
        }
        return new ChatStreamExecutor.ChatStreamPrepared(
                req.sessionId(), req.message(), req.userId(), req.clientMessageId(), gate, updatedSessionTitle, req.model(),
                anchorIds, req.preferences());
    }
}
