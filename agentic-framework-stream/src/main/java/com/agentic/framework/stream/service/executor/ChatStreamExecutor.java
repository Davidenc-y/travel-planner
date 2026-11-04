package com.agentic.framework.stream.service.executor;

import com.agentic.framework.stream.core.StreamPreflightContext;
import com.agentic.framework.stream.cancellation.TurnGate;

/**
 * M6-6-R1 Step 0：聊天流执行端口——由宿主规划模块的 {@code ChatService}
 * 实现，使中立流模块不依赖业务模块。
 */
public interface ChatStreamExecutor {

    ChatStreamPrepared prepareStream(Long userId, String sessionId, String message,
                                     String clientMessageId, String model);

    /** M23（E1）：携带消息内锚定快照的六参准备（旧五参 default 委托，双栈/既有实现零破坏）。 */
    default ChatStreamPrepared prepareStream(Long userId, String sessionId, String message,
                                             String clientMessageId, String model,
                                             java.util.List<Long> anchorIds) {
        return prepareStream(userId, sessionId, message, clientMessageId, model);
    }

    /** M23b（E4）：携带偏好标签的七参准备（六参 default 委托，preferences=null 语义不变）。 */
    default ChatStreamPrepared prepareStream(Long userId, String sessionId, String message,
                                             String clientMessageId, String model,
                                             java.util.List<Long> anchorIds,
                                             java.util.Map<String, Object> preferences) {
        return prepareStream(userId, sessionId, message, clientMessageId, model, anchorIds);
    }

    ChatStreamResult runStream(ChatStreamPrepared prepared, ChatProgressListener listener);

    /** 流式准备产物（gate 供流式路径复用，避免幂等门禁重复执行） */
    record ChatStreamPrepared(String sessionId, String message, Long userId,
                              String clientMessageId, TurnGate gate,
                              String sessionTitle, String model,
                              java.util.List<Long> anchorIds,
                              java.util.Map<String, Object> preferences)
            implements StreamPreflightContext {
        /** M23 前的七参兼容构造（锚定空集/无偏好），既有测试/调用点零改动。 */
        public ChatStreamPrepared(String sessionId, String message, Long userId,
                                  String clientMessageId, TurnGate gate,
                                  String sessionTitle, String model) {
            this(sessionId, message, userId, clientMessageId, gate, sessionTitle, model,
                    java.util.List.of(), null);
        }

        /** M23 的八参兼容构造（无偏好）。 */
        public ChatStreamPrepared(String sessionId, String message, Long userId,
                                  String clientMessageId, TurnGate gate,
                                  String sessionTitle, String model,
                                  java.util.List<Long> anchorIds) {
            this(sessionId, message, userId, clientMessageId, gate, sessionTitle, model,
                    anchorIds, null);
        }

        public boolean replay() {
            return !gate.proceed();
        }
    }

    /** 流式执行结果（BW-13：业务载荷外移——doneExtras 由业务侧组装，框架 verbatim 渲染）。
     *  CK-C5：itineraryId 框架字段退役→doneExtras("itineraryId") 承载（BW-13 通道完索单源）；
     *  JSON 路径消费键名保持 "itineraryId"（T-2 契约键不变）；不入 done 帧（SSE 金样字节不含）。 */
    record ChatStreamResult(String response, long aiTokens, boolean fallback,
                            Long assistantMessageId, String sessionTitle,
                            java.util.Map<String, Object> doneExtras) {

        /** CK-C5：T-2 消费面（doneExtras 取键；null/缺键=null 兼容）。 */
        public Long itineraryId() {
            Object v = doneExtras == null ? null : doneExtras.get("itineraryId");
            return v instanceof Number n ? n.longValue() : null;
        }
    }
}
