package com.travel.domain.pipeline.turn;

import com.agentic.framework.stream.turn.state.TurnState;
import com.agentic.framework.stream.turn.state.TurnStateMachine;
import com.agentic.framework.stream.turn.state.TurnStateStore;
import com.agentic.framework.stream.turn.state.TurnTransitionRejectedException;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.travel.common.entity.chat.ChatMessageIdem;
import com.travel.domain.repository.ChatMessageIdemMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * BU-8：TurnStateStore 的 MyBatis 实现（方案②：实现细节=idem 表+同事务+唯一键兜底
 * ——细节留业务，端口面在框架）。委托 {@link ChatPersistenceStep} 既有幂等行通道：
 * 状态机判定已由 ChatPersistenceStep.beginTurn 经 TurnStateMachine 承担，本适配器
 * 提供端口级的登记/查询/迁移/快照原语（快照面委托 ChatBreakpointStore 既有键族）。
 */
@Component
@RequiredArgsConstructor
public class IdemTurnStateStore implements TurnStateStore {

    private final ChatMessageIdemMapper idemMapper;
    private final com.travel.memory.pipeline.ChatBreakpointStore breakpointStore;

    @Override
    public TurnState find(String clientMessageId) {
        ChatMessageIdem row = idemMapper.selectById(clientMessageId);
        return row == null ? TurnState.ABSENT
                : TurnStateMachine.stateOf(row.getStatus());
    }

    @Override
    public void register(String clientMessageId, String sessionId, Map<String, String> attrs) {
        ChatMessageIdem row = new ChatMessageIdem();
        row.setClientMessageId(clientMessageId);
        row.setSessionId(sessionId);
        row.setStatus(ChatMessageIdem.STATUS_PENDING);
        row.setUpdatedAt(java.time.LocalDateTime.now());
        idemMapper.insert(row);
    }

    @Override
    public void transition(String clientMessageId, TurnState from, TurnState to,
                           Map<String, String> attrs) {
        TurnStateMachine.guard(from, to);
        ChatMessageIdem row = idemMapper.selectById(clientMessageId);
        if (row == null) {
            throw new IllegalStateException("idem row missing: " + clientMessageId);
        }
        TurnState actual = TurnStateMachine.stateOf(row.getStatus());
        if (actual != from) {
            throw new TurnTransitionRejectedException(
                    "stale transition: expected " + from + ", actual " + actual);
        }
        ChatMessageIdem patch = new ChatMessageIdem();
        patch.setStatus(to.name());
        patch.setUpdatedAt(LocalDateTime.now());
        int changed = idemMapper.update(patch, new UpdateWrapper<ChatMessageIdem>()
                .eq("client_message_id", clientMessageId)
                .eq("status", from.name()));
        if (changed == 0) {
            throw new TurnTransitionRejectedException(
                    "state changed concurrently: " + clientMessageId
                            + " (" + from + " -> " + to + ")");
        }
    }

    @Override
    public void saveBreakpoint(String clientMessageId, Map<String, String> snapshot) {
        // 断点快照委托既有 ChatBreakpointStore；快照无 sessionId 时回查登记行。
        if (snapshot == null) {
            return;
        }
        String sessionId = resolveSessionId(clientMessageId, snapshot);
        if (sessionId != null) {
            breakpointStore.saveBreakpoint(sessionId, clientMessageId, new java.util.HashMap<String, Object>(snapshot));
        }
    }

    @Override
    public Map<String, String> loadBreakpoint(String clientMessageId) {
        String sessionId = resolveSessionId(clientMessageId, null);
        if (sessionId == null) {
            return Map.of();
        }
        Map<String, Object> raw = breakpointStore.loadBreakpoint(sessionId, clientMessageId);
        if (raw == null || raw.isEmpty()) {
            return Map.of();
        }
        Map<String, String> snapshot = new LinkedHashMap<>();
        raw.forEach((key, value) -> {
            if (key != null && value != null) {
                snapshot.put(String.valueOf(key), String.valueOf(value));
            }
        });
        return Map.copyOf(snapshot);
    }

    private String resolveSessionId(String clientMessageId, Map<String, String> snapshot) {
        if (snapshot != null) {
            String fromSnapshot = snapshot.get("sessionId");
            if (fromSnapshot != null && !fromSnapshot.isBlank()) {
                return fromSnapshot;
            }
        }
        ChatMessageIdem row = idemMapper.selectById(clientMessageId);
        if (row == null || row.getSessionId() == null || row.getSessionId().isBlank()) {
            return null;
        }
        return row.getSessionId();
    }
}
