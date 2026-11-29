package com.travel.domain.pipeline;

import com.agentic.framework.stream.cancellation.TurnGate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * CV-F7b（op1，事务失效修复）：幂等登记独立 Bean——ChatPersistenceStep.execute 管线入口
 * 经本类代理调用 beginTurn（同类内自调用绕过 @Transactional 代理=事务失效三处之一）；
 * 事务语义与既有 beginTurn 逐字节等价（同事务追加用户消息+登记 PENDING）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChatTurnRegistrar {

    private final ChatPersistenceStep persistenceStep;

    @Transactional
    public TurnGate beginTurn(String sessionId, Long userId, String clientMessageId, String message) {
        return persistenceStep.beginTurnDirect(sessionId, userId, clientMessageId, message);
    }
}
