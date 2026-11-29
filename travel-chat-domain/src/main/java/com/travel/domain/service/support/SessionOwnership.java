package com.travel.domain.service.support;

import com.travel.common.entity.chat.ChatSession;
import com.travel.common.exception.BusinessException;
import com.travel.common.exception.ErrorCode;

/**
 * CV-H6④：会话所有权守卫单点（原四副本逐字同体 private 守卫收敛——
 * ChatServiceImpl/StreamPreparer/ChatSessionQueryServiceImpl/TurnLifecycleServiceImpl
 * 四面委托；persistence 面由调用方传入=依赖反转零新增）。
 */
public final class SessionOwnership {

    private SessionOwnership() {
    }

    /** 校验 userId 在位且 session 归属该用户；任一不满足抛对应业务异常。 */
    public static ChatSession requireOwnedSession(com.travel.domain.pipeline.ChatPersistenceStep step,
                                                  Long userId, String sessionId) {
        if (userId == null || userId <= 0) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED.code(), ErrorCode.UNAUTHORIZED.message());
        }
        ChatSession session = step.requireSession(sessionId);
        if (!userId.equals(session.getUserId())) {
            throw new BusinessException(ErrorCode.SESSION_ACCESS_DENIED.code(),
                    ErrorCode.SESSION_ACCESS_DENIED.message());
        }
        return session;
    }
}
