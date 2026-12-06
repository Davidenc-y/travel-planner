package com.travel.domain.service.turn;

import com.travel.domain.service.support.SessionOwnership;
import com.travel.domain.memory.SupervisorResultLedger;

import com.travel.domain.service.chat.ChatService;


import com.travel.common.entity.chat.ChatMessage;
import com.travel.common.entity.chat.ChatMessageIdem;
import com.travel.common.entity.chat.ChatSession;
import com.travel.common.exception.BusinessException;
import com.travel.common.exception.ErrorCode;
import com.travel.memory.sessionstore.SessionStorePort;
import com.agentic.framework.stream.cancellation.TurnCancellationBroadcaster;
import com.travel.memory.pipeline.ChatBreakpointStore;
import com.travel.domain.pipeline.ChatPersistenceStep;
import com.agentic.framework.stream.cancellation.registry.TurnCancellationRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Z-4a：轮次生命周期服务实现（自 ChatService 拆出——中断/清除断点/状态查询/最近可恢复轮次）。
 *
 * <p>AD-2a 接口化：原类改名 Impl+implements（方法体零变更），@Service 在 Impl；
 * 公共契约为 {@link TurnLifecycleService} 接口。</p>
 *
 * <p>E-4 式逐字迁移：方法体与 {@code requireOwnedSession} 守卫自 ChatService 原文搬运
 * （会话守卫的本类副本=四方法仅用作所有权校验、session 变量在体内未使用）；两个
 * 结果 record（{@link ChatService.TurnStatusResult} / {@link ChatService.LatestInterruptedTurn}）
 * 留守 ChatService（公共 API FQN 零变+既有测试引用面）；ChatService 保留同名委托方法
 * （公共 API 签名零变）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TurnLifecycleServiceImpl implements TurnLifecycleService {

    private final SessionStorePort sessionStorePort;
    private final ChatPersistenceStep chatPersistenceStep;
    private final ChatBreakpointStore breakpointStore;
    private final TurnCancellationRegistry cancellationRegistry;
    private final TurnCancellationBroadcaster cancellationBroadcaster;

    /** T-5c：恢复注入开关（CO-B1：默认 true 与 committed yml 等值——Nacos 压 false 仍可关=回退通道保留） */
    @Value("${travel.chat.supervisor.resume-ledger.enabled:true}")
    private boolean resumeLedgerEnabled = false;

    /** T-5c：子代理结果台账（optional 注入，null=零决策零注入） */
    private com.travel.domain.memory.SupervisorResultLedger supervisorResultLedger;

    @Autowired(required = false)
    void setSupervisorResultLedger(
            com.travel.domain.memory.SupervisorResultLedger supervisorResultLedger) {
        this.supervisorResultLedger = supervisorResultLedger;
    }

    /**
     * M6-36：中断在途轮次（PENDING → FAILED + Redis 中断标记）。
     *
     * <p>断点快照由 runStream 在路由前写入；若中断发生时尚未写入（步骤 3~7），
     * 重试将按 FAILED 语义整体重跑。</p>
     */
    public String interruptTurn(Long userId, String sessionId, String clientMessageId) {
        ChatSession session = requireOwnedSession(userId, sessionId);
        if (clientMessageId == null || clientMessageId.isBlank()) {
            throw new BusinessException(ErrorCode.IDEMPOTENCY_KEY_REQUIRED.code(),
                    ErrorCode.IDEMPOTENCY_KEY_REQUIRED.message());
        }
        ChatPersistenceStep.InterruptOutcome outcome =
                chatPersistenceStep.markTurnInterrupted(sessionId, clientMessageId);
        Long turnEpoch = outcome.attemptEpoch();
        if (turnEpoch != null) {
            // CV-A4（E-188）：行内带尝试身份——三副作用全部按 epoch 定向（flipped 与否均定向下发，
            // 对已结束尝试无害、对新尝试不可达）
            breakpointStore.markInterrupted(clientMessageId, turnEpoch);
            cancellationRegistry.cancel(clientMessageId, turnEpoch);
            cancellationBroadcaster.publishCancel(sessionId, clientMessageId, turnEpoch);
        } else {
            // 旧数据/未绑定行：保留原三副作用（当前轮显式取消=cancelCurrent）
            breakpointStore.markInterrupted(clientMessageId);
            cancellationRegistry.cancelCurrent(clientMessageId);
            cancellationBroadcaster.publishCancel(sessionId, clientMessageId);
        }
        if (outcome.flipped()) {
            log.info("[ChatInterrupt] 轮次已中断: sessionId={}, key={}", sessionId, clientMessageId);
            return "INTERRUPTED";   // CX-B3（F-6）：本轮 CAS 翻转成功=确定性终态随响应透传
        } else {
            // CP-A2（F-1 Fix2 interrupt 副作用解耦）：CAS flipped=false（行已终态——完成/失败
            // 与停止信号竞态）副作用仍幂等下发；WARN 一行不刷屏（重复 interrupt 至多一行）
            log.warn("[ChatInterrupt] CAS flipped=false（行已终态），中断副作用仍幂等下发: sessionId={}, key={}",
                    sessionId, clientMessageId);
            return null;   // CX-B3（F-6）：已终态行不知具体终态——null=前端回查兜底（≤2 轮）
        }
    }

    /**
     * M6-36：清除断点（用户发新消息时前端调用；prepareStream 侧另有双保险）。
     */
    public void clearBreakpoint(Long userId, String sessionId, String clientMessageId) {
        ChatSession session = requireOwnedSession(userId, sessionId);
        // CV-A4：捕获当前轮令牌（清除前），按其 attemptEpoch 定向取消副作用
        com.agentic.framework.stream.cancellation.TurnCancellation cur =
                cancellationRegistry.current(clientMessageId);
        breakpointStore.clearBreakpoint(sessionId, clientMessageId);
        // T-5e：单清同步——断点与台账同生共死（开关开时）
        if (resumeLedgerEnabled && supervisorResultLedger != null) {
            supervisorResultLedger.clear(sessionId, clientMessageId);
        }
        if (cur != null && cur.attemptEpoch() > 0) {
            cancellationRegistry.cancel(clientMessageId, cur.attemptEpoch());
            cancellationBroadcaster.publishCancel(sessionId, clientMessageId, cur.attemptEpoch());
        } else {
            cancellationRegistry.cancelCurrent(clientMessageId);
            cancellationBroadcaster.publishCancel(sessionId, clientMessageId);
        }
        log.info("[ChatInterrupt] 断点已清除: sessionId={}, key={}", sessionId, clientMessageId);
    }

    /**
     * M6-42：查询轮次状态（前端刷新后恢复重试入口）。
     *
     * <p>resumable = INTERRUPTED 且断点快照仍存在（Redis 30min TTL 窗口内）；
     * 新消息已把旧轮次置 FAILED，故返回 FAILED 时前端不显示重试。</p>
     */
    public ChatService.TurnStatusResult getTurnStatus(Long userId, String sessionId, String clientMessageId) {
        ChatSession session = requireOwnedSession(userId, sessionId);
        if (clientMessageId == null || clientMessageId.isBlank()) {
            throw new BusinessException(ErrorCode.IDEMPOTENCY_KEY_REQUIRED.code(),
                    ErrorCode.IDEMPOTENCY_KEY_REQUIRED.message());
        }
        ChatMessageIdem row = chatPersistenceStep.findTurn(sessionId, clientMessageId);
        if (row == null) {
            return new ChatService.TurnStatusResult(null, false, null);
        }
        boolean hasBreakpoint =
                !breakpointStore.loadBreakpoint(sessionId, clientMessageId).isEmpty();
        boolean resumable =
                ChatMessageIdem.STATUS_INTERRUPTED.equals(row.getStatus()) && hasBreakpoint;
        String userMessage = null;
        if (row.getUserMessageId() != null) {
            ChatMessage m = sessionStorePort.findMessageById(row.getUserMessageId());
            if (m != null) {
                userMessage = m.getContent();
            }
        }
        return new ChatService.TurnStatusResult(row.getStatus(), resumable, userMessage);
    }

    /**
     * M6-47：会话最近可恢复中断轮次（刷新/重进会话恢复重试入口）。
     *
     * <p>浏览器刷新/关闭页面时前端不会执行 handleStop（localStorage 无 key），
     * 因此刷新恢复不能依赖前端本地状态——由后端按"INTERRUPTED + 断点存在"
     * 权威查询，前端进入会话时直接获取。</p>
     */
    public ChatService.LatestInterruptedTurn getLatestInterruptedTurn(Long userId, String sessionId) {
        ChatSession session = requireOwnedSession(userId, sessionId);
        ChatMessageIdem row = chatPersistenceStep.findLatestInterrupted(sessionId);
        if (row == null) {
            return new ChatService.LatestInterruptedTurn(null, null, false);
        }
        boolean hasBreakpoint =
                !breakpointStore.loadBreakpoint(sessionId, row.getClientMessageId()).isEmpty();
        String userMessage = null;
        if (row.getUserMessageId() != null) {
            ChatMessage m = sessionStorePort.findMessageById(row.getUserMessageId());
            if (m != null) {
                userMessage = m.getContent();
            }
        }
        return new ChatService.LatestInterruptedTurn(
                row.getClientMessageId(), userMessage, hasBreakpoint && userMessage != null);
    }

    private ChatSession requireOwnedSession(Long userId, String sessionId) {
        // CV-H6④：守卫单点收敛（原四副本逐字同体 private 面委托 SessionOwnership）
        return SessionOwnership.requireOwnedSession(chatPersistenceStep, userId, sessionId);
    }
}
