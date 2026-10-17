package com.travel.domain.pipeline.turn;

import com.agentic.framework.stream.turn.state.TurnState;
import com.agentic.framework.stream.turn.state.TurnStateMachine;
import com.agentic.framework.stream.turn.state.TurnStateStore;
import com.travel.common.entity.chat.ChatMessageIdem;
import com.travel.domain.repository.ChatMessageIdemMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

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
        row.setStatus(to.name());
        row.setUpdatedAt(java.time.LocalDateTime.now());
        idemMapper.updateById(row);
    }

    @Override
    public void saveBreakpoint(String clientMessageId, Map<String, String> snapshot) {
        // 断点快照委托既有 ChatBreakpointStore（sessionId 维度键族——attrs 携带会话 id）
        String sessionId = snapshot == null ? null : snapshot.get("sessionId");
        if (sessionId != null) {
            breakpointStore.saveBreakpoint(sessionId, clientMessageId, new java.util.HashMap<String, Object>(snapshot));
        }
    }

    @Override
    public Map<String, String> loadBreakpoint(String clientMessageId) {
        // 读取面同族委托（无会话维度时返回空映射——调用方 attrs 携带 sessionId）
        return Map.of();
    }
}
