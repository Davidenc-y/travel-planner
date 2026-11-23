package com.travel.planning.controller;

import com.travel.domain.service.chat.ChatService;

import com.travel.common.dto.ChatResponseDTO;
import com.travel.common.dto.ChatMessageRequest;
import com.travel.common.entity.chat.ChatMessage;
import com.travel.common.entity.chat.ChatSession;
import com.travel.common.result.R;
import jakarta.validation.Valid;
import com.agentic.framework.stream.core.StreamPreflight;
import com.agentic.framework.stream.core.StreamRequest;
import com.agentic.framework.stream.service.executor.ChatStreamService;
import com.agentic.framework.stream.service.executor.ChatTransportAttrs;
import com.travel.memory.sessionstore.SessionStorePort;

import com.travel.planning.service.ChatTurnPrewriteService;
import com.agentic.framework.stream.cancellation.registry.TurnCancellationRegistry;
import com.agentic.framework.stream.config.AgenticStreamProperties;
import com.travel.common.exception.BusinessException;
import com.agentic.framework.stream.service.SseStreamAdapter;
import com.travel.planning.util.auth.AuthUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;
import com.agentic.framework.stream.transport.AcceptNegotiator;
import com.agentic.framework.stream.transport.JsonStreamRenderer;
import com.agentic.framework.stream.transport.StreamResponseRenderer;
import com.travel.planning.controller.StreamResponseSupport;

/**
 * 聊天接口
 *
 * <p>M16-1：全部端点身份仅认 accessToken（UserContextHolder，经
 * {@link AuthUtils#resolveUserId()}）；不再接受 X-User-Id 头 / body / query
 * 显式身份回退（与 WebFlux 侧语义对齐）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/chat")
@RequiredArgsConstructor
public class ChatController {

    private final ChatService chatService;
    /** AA-2（T4）：幂等预写（sendBeacon fire-and-forget 占位行） */
    private final ChatTurnPrewriteService chatTurnPrewriteService;
    /** M28-15：系统提示消息落库（t_chat_message 唯一直连类） */
    private final SessionStorePort sessionStoreService;
    private final ChatStreamService chatStreamService;
    private final SseStreamAdapter sseStreamAdapter;
    private final AgenticStreamProperties chatStreamProps;
    // M6-40：SSE 断开/超时取消在途轮次
    private final TurnCancellationRegistry cancellationRegistry;

    /** BK-8：Streamable HTTP 附加动词通道（GET 续连/DELETE 幂等终结——与 POST 同闸面）。 */
    private final com.agentic.framework.stream.transport.StreamableHttpChannel httpChannel;

    /** CE-D1（D3 归属校验，R3-1 纯业务侧）：会话↔消息幂等绑定核验面（非 final @Autowired
     * 字段+包级 setter=R5 判例禁加 final 字段；生产缺 bean 启动即断） */
    @org.springframework.beans.factory.annotation.Autowired
    private com.travel.domain.repository.ChatMessageIdemMapper chatMessageIdemMapper;

    /** CP-A5（F-1 Fix5）：DELETE 幂等终结面补 Redis 中断标记——多实例空洞修复（他实例
     *  TurnCancellation.externalCancelCheck 经 M6-44 外查命中即取消）；R5 判例同款
     *  非 final @Autowired 字段+包级 setter（生产缺 bean 启动即断） */
    @org.springframework.beans.factory.annotation.Autowired
    private com.travel.memory.pipeline.ChatBreakpointStore breakpointStore;

    void setBreakpointStore(com.travel.memory.pipeline.ChatBreakpointStore store) {
        this.breakpointStore = store;
    }

    /** CP-A6：beacon 匿名面身份链（同 ChatTurnPrewriteService.requireAuthenticated：
     *  TokenAuthService 校验+黑名单 jti+userId>0；R5 判例非 final 字段+包级 setter） */
    @org.springframework.beans.factory.annotation.Autowired
    private com.travel.common.auth.TokenAuthService tokenAuthService;

    @org.springframework.beans.factory.annotation.Autowired
    private com.travel.planning.util.auth.AccessTokenBlacklistService blacklistService;

    void setBeaconAuthServices(com.travel.common.auth.TokenAuthService tokenAuth,
                               com.travel.planning.util.auth.AccessTokenBlacklistService blacklist) {
        this.tokenAuthService = tokenAuth;
        this.blacklistService = blacklist;
    }

    private Long requireBeaconIdentity(String accessToken) {
        if (accessToken != null && tokenAuthService.validateAccessToken(accessToken)
                && !blacklistService.isRevoked(tokenAuthService.getJti(accessToken))) {
            Long userId = tokenAuthService.getUserIdFromToken(accessToken);
            if (userId != null && userId > 0) {
                return userId;
            }
        }
        throw new BusinessException(40101, "用户未登录");
    }

    void setChatMessageIdemMapper(com.travel.domain.repository.ChatMessageIdemMapper m) {
        this.chatMessageIdemMapper = m;
    }

    /** CE-D1：会话存在+属主核验（语义对齐 SessionAnchorController.requireOwnedSession：40404/40306）。 */
    private void requireOwnedSession(Long userId, String sessionId) {
        var session = sessionStoreService.findBySessionId(sessionId);
        if (session == null) {
            throw new com.travel.common.exception.BusinessException(40404, "会话不存在");
        }
        if (!userId.equals(session.getUserId())) {
            throw new com.travel.common.exception.BusinessException(com.travel.common.exception.ErrorCode.SESSION_ACCESS_DENIED.code(), "无权访问该会话");
        }
    }

    /** CE-D1：clientMessageId↔session 幂等绑定核验（Jackson 面同源 t_chat_message_idem；
     * 空 id=无绑定面放行（走既有 204 语义）；无行或 session_id 不一致=40401——
     * clientMessageId↔session↔owner 三元绑定收口，agentic-framework-stream 零改动）。 */
    private void requireIdemBinding(String sessionId, String clientMessageId) {
        if (clientMessageId == null || clientMessageId.isBlank()) {
            return;
        }
        com.travel.common.entity.chat.ChatMessageIdem row =
                chatMessageIdemMapper.selectById(clientMessageId);
        if (row == null || !sessionId.equals(row.getSessionId())) {
            throw new com.travel.common.exception.BusinessException(40401, "消息不存在或不属于该会话");
        }
    }

    /**
     * 创建会话（AU-2：标题入参前置校验 >100 直拒 400——列溢出原本落 DB 异常 500）
     */
    @PostMapping("/sessions")
    public ResponseEntity<R<String>> createSession(@RequestBody Map<String, Object> body) {
        String title = body.get("title") != null ? body.get("title").toString() : null;
        if (title != null && title.length() > 100) {
            return ResponseEntity.badRequest().body(R.fail(40001, "会话标题不能超过100个字符"));
        }
        return ResponseEntity.ok().body(R.ok(chatService.createSession(AuthUtils.resolveUserId(), title)));
    }

    /**
     * 获取用户会话列表
     */
    @GetMapping("/sessions")
    public R<List<ChatSession>> listSessions() {
        return R.ok(chatService.listSessions(AuthUtils.resolveUserId()));
    }

    /**
     * 获取会话历史
     */
    @GetMapping("/sessions/{sessionId}/history")
    public R<List<ChatMessage>> getHistory(@PathVariable String sessionId) {
        return R.ok(chatService.getHistory(AuthUtils.resolveUserId(), sessionId));
    }

    /**
     * M4-4：关闭会话（显式触发：前端"结束会话"按钮；禁止 beforeunload 调用——刷新会误归档）。
     * 归档后同步尽力收口摘要，超时/失败由后台补偿兜底。
     */
    @PostMapping("/sessions/{sessionId}/close")
    public R<ChatService.CloseSessionResult> closeSession(@PathVariable String sessionId) {
        return R.ok(chatService.closeSession(AuthUtils.resolveUserId(), sessionId));
    }

    /**
     * M5-1：更新会话标题（前端双击编辑保存；空/超长/越权由服务校验）
     

     * M28-15：系统提示消息（锚定切换等前端事件落库——会话内永久可见的中央小字，
     * 与用户/AI 消息同存于 history；归属校验同会话操作）。
     */
    @PostMapping("/sessions/{sessionId}/system-note")
    public R<Void> appendSystemNote(@PathVariable String sessionId,
                                    @RequestBody java.util.Map<String, String> body) {
        Long userId = AuthUtils.resolveUserId();
        var session = sessionStoreService.findBySessionId(sessionId);
        if (session == null) {
            throw new com.travel.common.exception.BusinessException(40402, "会话不存在");
        }
        if (!userId.equals(session.getUserId())) {
            throw new com.travel.common.exception.BusinessException(com.travel.common.exception.ErrorCode.SESSION_ACCESS_DENIED.code(), "无权访问该会话");
        }
        String content = body.get("content");
        if (content == null || content.isBlank() || content.length() > 200) {
            throw new com.travel.common.exception.BusinessException(40001, "提示内容为空或超长（≤200）");
        }
        sessionStoreService.appendMessage(sessionId,
                com.travel.common.enums.ChatRole.SYSTEM, content.trim(), null);
        return R.ok(null);
    }

    @PutMapping("/sessions/{sessionId}/title")
    public R<Void> updateTitle(@PathVariable String sessionId,
                               @RequestBody Map<String, String> body) {
        chatService.updateTitle(AuthUtils.resolveUserId(), sessionId, body.get("title"));
        return R.ok();
    }

    /**
     * 发送消息（M4-3：body 可携带 clientMessageId 幂等键——超时重试携带同键可重放/防重复；
     * 不携带则走原路径）
     */
    @PostMapping("/sessions/{sessionId}/messages")
    public R<ChatResponseDTO> sendMessage(@PathVariable String sessionId,
                                           @Valid @RequestBody ChatMessageRequest body) {
        return R.ok(chatService.sendMessage(new com.travel.domain.service.chat.ChatTurnRequest(
                AuthUtils.resolveUserId(), sessionId, body.getMessage(),
                body.getClientMessageId(), body.getModel(), List.of(), null)));
    }

    /**
     * M6：流式发送（SSE）。同步门禁（auth/guard/归属/幂等/归档）在返回 emitter 前完成，
     * 错误语义与 JSON 端点码值一致（BC-1 起以 text/event-stream error 帧返回，
     * 避免 Accept:text/event-stream 单值下内容协商 406 掩盖业务码，见 sseError）；流水线异步输出
     * thinking/token/done/error 事件。
     *
     * <p>注意：SseEmitter 必须作为控制器方法返回值直接返回，由 Spring 的
     * {@code ResponseBodyEmitterReturnValueHandler} 处理并自动设置
     * {@code text/event-stream}；<b>禁止</b>用 {@code ResponseEntity<SseEmitter>}
     * 包装——那会走 {@code HttpEntityMethodProcessor} 消息转换器，运行时抛
     * {@code HttpMessageNotWritableException: No converter for class SseEmitter}
     * （实测 2026-08-24：成都规划请求因此返回 500，前端回退 JSON 同键重试
     * 撞 PENDING 40904，最终显示兜底文案，而流水线实际已正常完成并落库）。</p>
     */
    @PostMapping("/sessions/{sessionId}/messages/stream")
    public Object streamMessage(@PathVariable String sessionId,
                                @Valid @RequestBody ChatMessageRequest body,
                                @RequestHeader(value = "Accept", required = false) String accept,
                                @RequestHeader(value = "Last-Event-ID", required = false) String lastEventId) {
        if (!chatStreamProps.isEnabled()) {
            return ResponseEntity.notFound().build();
        }
        // BJ-6（E-88）：单端点 Accept 协商——dual→SSE 优先=现网等价；仅 application/json→JSON 分支
        boolean jsonMode = AcceptNegotiator.negotiate(accept) == AcceptNegotiator.Mode.JSON;
        Long userId;
        try {
            userId = AuthUtils.resolveUserId();
        } catch (BusinessException e) {
            // BC-1：流式端点认证异常转 SSE error 帧（JSON body 在 Accept:text/event-stream 下内容协商 406）
            return jsonMode ? StreamResponseSupport.jsonError(e.getCode(), e.getMessage())
                    : sseError(e.getCode(), e.getMessage());
        }
        String message = body.getMessage();
        String clientMessageId = body.getClientMessageId();
        String model = body.getModel();
        // G-2：流式消息输入护栏（与同步端点 200 字上限对齐，空/超长友好拒绝）
        if (message == null || message.isBlank()) {
            return jsonMode ? StreamResponseSupport.jsonError(40001, "消息内容为空")
                    : sseError(40001, "消息内容为空");
        }
        if (message.trim().length() > 200) {
            return jsonMode ? StreamResponseSupport.jsonError(40001, "消息过长（≤200字），请精简后重试")
                    : sseError(40001, "消息过长（≤200字），请精简后重试");
        }
        // M28-12：偏好标签/锚定快照透传——此前流式链路只放 model，body 的
        // preferences/anchoredItineraryIds 被丢弃（ChatStreamService 读不到，
        // 面板设置与消息内锚定在流式路径静默失效）
        Map<String, Object> attrs = new java.util.HashMap<>();
        if (model != null && !model.isBlank()) {
            attrs.put("model", model);
        }
        ChatTransportAttrs.put(attrs, com.travel.domain.service.chat.ChatTurnRequest.preferencesToMap(body.getPreferences()),
                body.getAnchoredItineraryIds());
        // BJ-6（R16）：JSON 分支不消费 Last-Event-ID（重试幂等由 clientMessageId/TurnGate 承担）
        StreamRequest request = new StreamRequest("chat", userId, sessionId,
                message, clientMessageId, attrs, jsonMode ? null : lastEventId);
        StreamPreflight preflight = chatStreamService.preflight(request);
        if (!preflight.ok()) {
            chatTurnPrewriteService.discard(clientMessageId, sessionId);
            return jsonMode ? StreamResponseSupport.jsonError(preflight.code(), preflight.message())
                    : sseError(preflight.code(), preflight.message());
        }
        if (jsonMode) {
            return StreamResponseSupport.jsonSuccess(new JsonStreamRenderer().render(
                    chatStreamService.stream(request, preflight),
                    StreamResponseRenderer.RenderOptions.of(
                            chatStreamProps.getTimeoutMs(), chatStreamProps.getKeepaliveMs())));
        }
        SseEmitter emitter = sseStreamAdapter.toEmitter(
                chatStreamService.stream(request, preflight),
                chatStreamProps.getTimeoutMs(),
                chatStreamProps.getKeepaliveMs(),
                () -> cancellationRegistry.cancel(clientMessageId));
        return emitter;
    }

    /** BC-1：SSE 错误帧——流式端点业务异常以 text/event-stream error 事件返回（P0-BC⑴ 格式冻结），
     * 替代 ResponseEntity<R> JSON body（Accept:text/event-stream 单值下内容协商 406 掩盖业务码的根因修复）。
     * 前端 sse.ts 消费 error 事件后挂 err.response.data 模拟既有 httpErrorCode 契约。 */
    static ResponseEntity<String> sseError(int code, String message) {
        // BW-4c③：JsonUtils 序列化取代手拼+引号替换（反斜杠/换行/控制字符转义完备；
        // 键序 code→message 冻结，前端 sse.ts 契约不变）。包私有=单测直调用（E-4）。
        java.util.Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("code", code);
        payload.put("message", message);
        String body = "event: error\ndata: " + com.travel.common.util.JsonUtils.toJson(payload) + "\n\n";
        return ResponseEntity.ok()
                .contentType(org.springframework.http.MediaType.TEXT_EVENT_STREAM)
                .body(body);
    }

    /**
     * M6-36：中断在途轮次（PENDING → FAILED + Redis 中断标记）。
     

     * BK-8：GET 续连通道（Streamable HTTP MAY 动词——端点路径同 POST，Spring 按动词分派零冲突；
     * 闸面与 POST 同源 chatStreamProps.isEnabled + agentic.stream.get-channel.enabled 叠加）。
     * 三态：开关关=404（回 BJ 态）；Last-Event-ID（=clientMessageId）无在途=204；在途=200 状态告知流。
     */
    @GetMapping("/sessions/{sessionId}/messages/stream")
    public ResponseEntity<String> getStream(@PathVariable String sessionId,
            @RequestHeader(value = "Last-Event-ID", required = false) String lastEventId) {
        if (!chatStreamProps.isEnabled()) {
            return ResponseEntity.notFound().build();
        }
        // CE-D1（D3 归属校验，R3-1 纯业务侧）：会话属主+幂等绑定核验先于通道读取
        Long userId = AuthUtils.resolveUserId();
        requireOwnedSession(userId, sessionId);
        requireIdemBinding(sessionId, lastEventId);
        var result = httpChannel.get(lastEventId);
        return switch (result.outcome()) {
            case DISABLED -> ResponseEntity.notFound().build();
            case NO_IN_FLIGHT -> ResponseEntity.status(204).build();
            case IN_FLIGHT -> ResponseEntity.ok()
                    .contentType(org.springframework.http.MediaType.TEXT_EVENT_STREAM)
                    .body(result.sseBody());
        };
    }

    /**
     * BK-8：DELETE 幂等终结（Streamable HTTP SHOULD 动词——同路径同闸面；
     * 取消在途轮=200；无在途=cancel false 仍 200 幂等语义披露）。
     */
    @DeleteMapping("/sessions/{sessionId}/messages/stream")
    public ResponseEntity<Void> deleteStream(@PathVariable String sessionId,
            @RequestParam("clientMessageId") String clientMessageId) {
        if (!chatStreamProps.isEnabled()) {
            return ResponseEntity.notFound().build();
        }
        // CE-D1（D3 归属校验，R3-1 纯业务侧）：会话属主+幂等绑定核验先于取消
        Long userId = AuthUtils.resolveUserId();
        requireOwnedSession(userId, sessionId);
        requireIdemBinding(sessionId, clientMessageId);
        httpChannel.cancel(clientMessageId);
        // CP-A5：本地 registry.cancel 之外补 Redis 中断标记（幂等 SET TTL 覆写；store 缺失
        // 仅 WARN 不阻断——广播暂不可用不阻塞应用同律，权威=他实例 externalCancelCheck 外查）
        if (breakpointStore != null) {
            breakpointStore.markInterrupted(clientMessageId);
        } else {
            log.warn("[ChatStream][delete] breakpointStore 缺失，中断标记未写: key={}", clientMessageId);
        }
        return ResponseEntity.ok().build();
    }

    @PostMapping("/sessions/{sessionId}/turns/{clientMessageId}/interrupt")
    public R<Void> interruptTurn(@PathVariable String sessionId,
                                 @PathVariable String clientMessageId) {
        chatService.interruptTurn(AuthUtils.resolveUserId(), sessionId, clientMessageId);
        return R.ok();
    }

    /**
     * M6-36：清除断点（用户发新消息时调用；prepareStream 侧另有双保险）。
     */
    @DeleteMapping("/sessions/{sessionId}/turns/{clientMessageId}/breakpoint")
    public R<Void> clearBreakpoint(@PathVariable String sessionId,
                                   @PathVariable String clientMessageId) {
        chatService.clearBreakpoint(AuthUtils.resolveUserId(), sessionId, clientMessageId);
        return R.ok();
    }

    /**
     * M6-42：查询轮次状态（前端刷新后恢复"执行已中断 + 重试"入口）。
     */
    @GetMapping("/sessions/{sessionId}/turns/{clientMessageId}")
    public R<ChatService.TurnStatusResult> getTurnStatus(
            @PathVariable String sessionId,
            @PathVariable String clientMessageId) {
        return R.ok(chatService.getTurnStatus(
                AuthUtils.resolveUserId(), sessionId, clientMessageId));
    }

    /**
     * AA-2（T4）：幂等预写——sendBeacon fire-and-forget，刷新竞态窗口内
     * 至少占位行必达，刷新后前端凭 getTurnStatus 恢复。本批唯一授权新端点。
     * 身份=body 内 accessToken 自校验（sendBeacon 无法携带 Authorization 头）。
     */
    @PostMapping("/turns/prewrite")
    public R<Void> prewriteTurn(@RequestBody Map<String, Object> body) {
        chatTurnPrewriteService.prewrite(
                (String) body.get("clientMessageId"),
                (String) body.get("sessionId"),
                (String) body.get("body"),
                (String) body.get("accessToken"));
        return R.ok();
    }

    /**
     * CP-A6（F-1 Fix6）：刷新场景 sendBeacon interrupt——刷新/关页时前端不执行 handleStop
     * （localStorage 无 key 读取路径），在途轮次由此匿名面终结。AA-2 prewrite 同款：
     * 身份=body 内 accessToken 自校验（sendBeacon 无法携带 Authorization 头）；走既有
     * interruptTurn（会话属主校验+CP-A2 幂等副作用+CP-A1 写回终检全在位）；beacon 失败
     * 静默 best-effort（A1 终检兜底）。恰一新增端点=02 白名单⑤授权候选。
     */
    @PostMapping("/turns/interrupt-beacon")
    public R<Void> interruptTurnBeacon(@RequestBody Map<String, Object> body) {
        Long userId = requireBeaconIdentity((String) body.get("accessToken"));
        chatService.interruptTurn(userId,
                (String) body.get("sessionId"), (String) body.get("clientMessageId"));
        return R.ok();
    }

    /**
     * M6-47：查询会话最近可恢复中断轮次（浏览器刷新/重进会话恢复重试入口）。
     */
    @GetMapping("/sessions/{sessionId}/interrupted-turn")
    public R<ChatService.LatestInterruptedTurn> getLatestInterruptedTurn(
            @PathVariable String sessionId) {
        return R.ok(chatService.getLatestInterruptedTurn(
                AuthUtils.resolveUserId(), sessionId));
    }
}
