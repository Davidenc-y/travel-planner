package com.travel.domain.pipeline;

import com.travel.memory.pipeline.ChatIdempotencyProperties;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.common.entity.chat.ChatMessage;
import com.travel.common.exception.ErrorCode;
import com.travel.common.entity.chat.ChatMessageIdem;
import com.travel.common.entity.chat.ChatSession;
import com.travel.common.enums.ChatRole;
import com.travel.common.exception.BusinessException;
import com.travel.common.util.TextTokens;
import com.agentic.framework.stream.cancellation.TurnGate;
import com.agentic.framework.stream.turn.state.TurnAdmission;
import com.agentic.framework.stream.turn.state.TurnState;
import com.agentic.framework.stream.turn.state.TurnStateMachine;
import com.travel.memory.anchor.SessionAnchorStore;
import com.travel.memory.sessionstore.SessionStorePort;
import com.travel.domain.repository.ChatMessageIdemMapper;
import com.travel.domain.repository.ChatMessageMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import com.travel.common.util.JsonUtils;

/**
 * M3-11/M3-18：MessagePipeline 步骤 2「持久化」+ 步骤 9「落库」。
 * 会话校验 + 用户消息落库 + AI 响应落库从 ChatService 抽出为独立可测步骤。
 *
 * <p>M4-3/P0-3：新增消息级幂等门禁（beginTurn/completeTurn/failTurn）。
 * 检查点前移到 appendUserMessage 之前——用户消息落库与 PENDING 登记同事务，
 * 杜绝"超时重试重复追加用户消息"（M4-0-R1 评审 D3-1）。不带幂等键的请求
 * 走原路径（灰度双轨）。</p>
 *
 * <p>M6-55/T2：轮次状态转移表（事件 × 当前态 → 目标态，回归基准）：</p>
 * <pre>
 * 事件 \ 当前态      PENDING     INTERRUPTED  FAILED      COMPLETED
 * 用户停止          INTERRUPTED -           -          -
 * 新消息终止在途     FAILED      -           -          -
 * 同键重试（有断点） -           PENDING(跳3~7) PENDING(跳3~7) 重放
 * 同键重试（无断点） -           PENDING(全量)  PENDING(全量) 重放
 * 正常完成          COMPLETED   -           -          -
 * 异常/兜底         FAILED      -           -          -
 * </pre>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChatPersistenceStep implements ChatPipelineStep {

    /** B3.2：步骤顺序——M3-11 步骤 2「持久化」（依据 R7-pipeline-mapping 现发送链步骤序 2，ChatService beginTurn :217）。
     * 生命周期事件型：映射表标注单一 order() 语义不成立（14 调用点多相位），此序号仅表发送链首相位（beginTurn）。 */
    static final int STEP_ORDER = 2;

    @Override
    public int order() {
        return STEP_ORDER;
    }

    /** CV-F7b（op1）：Registrar 经 setter 注入（R5 判例：@Autowired(required=false) setter）；
     *  直构/未注入=fallback 同类直调=事务失效面如实保留并披露——生产装配路径必经代理。
     *  CV 审计修复（P0 启动阻断）：ChatTurnRegistrar 的构造器依赖本类，本类再经 setter 要 Registrar
     *  =构造环，Spring 默认禁止循环引用→planning 启动即败（F7b 起潜伏，无容器级 boot 测试的闸门
     *  全绿掩盖）。setter 形参加 @Lazy=注入惰性解析代理，首次调用才实例化 Registrar，环被打破。
     *  （原字段上也挂了一份 @Autowired(required=false)=重复注入点，一并去掉只留 setter。） */
    private ChatTurnRegistrar turnRegistrar;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setTurnRegistrar(
            @org.springframework.context.annotation.Lazy ChatTurnRegistrar turnRegistrar) {
        this.turnRegistrar = turnRegistrar;
    }

    /** CV-F7b：经代理或 fallback 直调（两形态统一入口）。 */
    private TurnGate beginTurnViaRegistrar(String sessionId, Long userId,
                                           String clientMessageId, String message) {
        if (turnRegistrar != null) {
            return turnRegistrar.beginTurn(sessionId, userId, clientMessageId, message);
        }
        return beginTurnDirect(sessionId, userId, clientMessageId, message); // fallback=旧行为（直构面，事务失效如实保留）
    }

    private final SessionStorePort sessionStorePort;
    private final ChatMessageIdemMapper idemMapper;
    private final ChatIdempotencyProperties idemProps;

    /** AC-1a（L14）：M23 per-turn 锚定快照读源/写面——optional setter 注入（AB-5c-1
     * optional-setter 先例），缺省（未注入）=快照零动作，既有 3 参构造点全部零 diff。 */
    private SessionAnchorStore sessionAnchorStore;
    private ChatMessageMapper chatMessageMapper;
    private final ObjectMapper anchorSnapshotMapper = JsonUtils.getMapper();

    @Autowired(required = false)
    void setSessionAnchorStore(SessionAnchorStore sessionAnchorStore) {
        this.sessionAnchorStore = sessionAnchorStore;
    }

    @Autowired(required = false)
    void setChatMessageMapper(ChatMessageMapper chatMessageMapper) {
        this.chatMessageMapper = chatMessageMapper;
    }

    /**
     * 校验会话存在；不存在抛 40404（语义与 ChatService 原实现一致）。
     */
    public ChatSession requireSession(String sessionId) {
        ChatSession session = sessionStorePort.findBySessionId(sessionId);
        if (session == null) {
            throw new BusinessException(ErrorCode.SESSION_NOT_FOUND, "会话不存在: " + sessionId);
        }
        return session;
    }

    /**
     * M4-3：轮次开始门禁（在 appendUserMessage 之前调用）。
     *
     * <p>命中 COMPLETED → 重放 assistant 响应（不落任何库，不看会话状态）；
     * 命中 PENDING → 40904（客户端同键退避重试，杜绝与在途请求双跑）；
     * 命中 FAILED → 状态回 PENDING，复用原用户消息重新执行；
     * 未命中 → 同事务追加用户消息 + 登记 PENDING（唯一键兜底并发双发）。
     * 幂等键为空或开关关 → 全新执行（原路径）。</p>
     */
    /** CV-F7b（op1）：直调面（经 ChatTurnRegistrar 独立 Bean 代理调用=事务生效；
     *  本方法不再直接走代理=同类自调用失效面消除）。 */
    @Transactional
    TurnGate beginTurnDirect(String sessionId, Long userId, String clientMessageId, String message) {
        if (clientMessageId == null || clientMessageId.isBlank() || !idemProps.isEnabled()) {
            return TurnGate.fresh();
        }
        ChatMessageIdem existing = idemMapper.selectById(clientMessageId);
        if (existing != null) {
            if (!sessionId.equals(existing.getSessionId())) {
                // CF-C3：40302 三用异味分叉——注入守卫 40302 不动，幂等归属独立 40907（判例：新码同轮 Mapper+前端）
                throw new BusinessException(ErrorCode.IDEMPOTENCY_SESSION_BOUND.code(),
                        "幂等键已绑定其他会话: " + clientMessageId);
            }
            // BU-8：状态判定/准入全部委托框架状态机（R4 边界：框架产出枚举，
            // 业务码 40904/重放/复用翻译留在本层）
            TurnState state = TurnStateMachine.stateOf(existing.getStatus());
            TurnAdmission admission = TurnStateMachine.admit(state, existing.getUserMessageId() != null);
            switch (admission) {
                case RESUMED_WITH_BREAKPOINT -> {
                    return replayOf(existing);
                }
                case DUPLICATE_IN_FLIGHT ->
                        throw new BusinessException(ErrorCode.MESSAGE_PROCESSING, "消息处理中，请稍后重试");
                case FRESH -> {
                    // AA-2（T4）：占位行收编（PENDING+userMessageId NULL）——补追加用户
                    // 消息+条件回填（仅 NULL 可抢，并发双发仍 40904）；真实在途行
                    // （userMessageId 非空）在 admit 已判 DUPLICATE_IN_FLIGHT。
                    Long userMessageId = sessionStorePort.appendMessage(
                            sessionId, ChatRole.USER, message, TextTokens.estimate(message));
                    existing.setUserMessageId(userMessageId);
                    existing.setUpdatedAt(LocalDateTime.now());
                    int adopted = idemMapper.update(existing,
                            new UpdateWrapper<ChatMessageIdem>()
                                    .eq("client_message_id", existing.getClientMessageId())
                                    .isNull("user_message_id"));
                    if (adopted == 0) {
                        throw new BusinessException(ErrorCode.MESSAGE_PROCESSING, "消息处理中，请稍后重试");
                    }
                    return TurnGate.freshAppended();
                }
                case RESUMED_FULL -> {
                    TurnStateMachine.guard(TurnState.FAILED, TurnState.PENDING);
                    existing.setStatus(ChatMessageIdem.STATUS_PENDING);
                    existing.setAssistantMessageId(null);
                    existing.setAttemptEpoch(null);   // CV-A3：新尝试从"未绑定"开始（bindAttempt 再绑定本尝试身份）
                    existing.setUpdatedAt(LocalDateTime.now());
                    idemMapper.updateById(existing);
                    return TurnGate.reuse();
                }
            }
        }
        TurnStateMachine.guard(TurnState.ABSENT, TurnState.PENDING);
        Long userMessageId = sessionStorePort.appendMessage(
                sessionId, ChatRole.USER, message, TextTokens.estimate(message));
        ChatMessageIdem row = new ChatMessageIdem();
        row.setClientMessageId(clientMessageId);
        row.setSessionId(sessionId);
        row.setUserMessageId(userMessageId);
        row.setStatus(ChatMessageIdem.STATUS_PENDING);
        row.setUpdatedAt(LocalDateTime.now());
        try {
            idemMapper.insert(row);
        } catch (DuplicateKeyException e) {
            // 并发双发同键：先到者已登记 PENDING，后到者按"处理中"语义返回
            throw new BusinessException(ErrorCode.MESSAGE_PROCESSING, "消息处理中，请稍后重试");
        }
        return TurnGate.freshAppended();
    }

    /** COMPLETED 重放：取关联 assistant 消息内容；缺失（防御）按 FAILED 复用重跑 */
    private TurnGate replayOf(ChatMessageIdem row) {
        if (row.getAssistantMessageId() != null) {
            ChatMessage assistant = sessionStorePort.findMessageById(row.getAssistantMessageId());
            if (assistant != null && assistant.getContent() != null) {
                return TurnGate.replay(assistant.getContent(), assistant.getTokens());
            }
        }
        log.warn("[Idempotency] COMPLETED 记录缺失 assistant 消息，转为重新执行: key={}",
                row.getClientMessageId());
        row.setStatus(ChatMessageIdem.STATUS_FAILED);
        row.setUpdatedAt(LocalDateTime.now());
        idemMapper.updateById(row);
        return TurnGate.reuse();
    }

    /**
     * M4-3：轮次成功收口（路由产出真实回答，assistant 已落库）。
     */
    /**
     * CV-A3：带尝试身份的成功收口——条件更新 {@code status='PENDING' AND (attempt_epoch <=> ?)}；
     * {@code attemptEpoch=null} 不加 epoch 条件（旧行为）。
     */
    public void completeTurn(String clientMessageId, Long assistantMessageId, Long attemptEpoch) {
        if (clientMessageId == null || clientMessageId.isBlank() || !idemProps.isEnabled()) {
            return;
        }
        UpdateWrapper<ChatMessageIdem> wrapper = new UpdateWrapper<ChatMessageIdem>()
                .eq("client_message_id", clientMessageId)
                .eq("status", ChatMessageIdem.STATUS_PENDING)
                .set("status", ChatMessageIdem.STATUS_COMPLETED)
                .set("assistant_message_id", assistantMessageId)
                .set("updated_at", LocalDateTime.now());
        if (attemptEpoch != null) {
            wrapper.apply("attempt_epoch <=> {0}", attemptEpoch);
        }
        idemMapper.update(null, wrapper);
    }

    /**
     * M4-3：轮次失败收口（路由返回兜底文案）——重试命中 FAILED 重新执行，不重放兜底。
     */
    /**
     * CV-A3：带尝试身份的失败收口——条件更新 {@code status='PENDING' AND (attempt_epoch <=> ?)}；
     * {@code attemptEpoch=null} 不加 epoch 条件（旧行为）。
     */
    public void failTurn(String clientMessageId, Long attemptEpoch) {
        if (clientMessageId == null || clientMessageId.isBlank() || !idemProps.isEnabled()) {
            return;
        }
        UpdateWrapper<ChatMessageIdem> wrapper = new UpdateWrapper<ChatMessageIdem>()
                .eq("client_message_id", clientMessageId)
                .eq("status", ChatMessageIdem.STATUS_PENDING)
                .set("status", ChatMessageIdem.STATUS_FAILED)
                .set("assistant_message_id", null)
                .set("updated_at", LocalDateTime.now());
        if (attemptEpoch != null) {
            wrapper.apply("attempt_epoch <=> {0}", attemptEpoch);
        }
        idemMapper.update(null, wrapper);
    }

    /**
     * M6-36：中断登记——PENDING → FAILED（复用既有失败语义：同键重试重新执行）。
     *
     * @return 是否发生 PENDING→FAILED 迁移；COMPLETED/FAILED/不存在均不动作
     */
    /**
     * CV-A3：带尝试身份的中断登记（PENDING→FAILED）——条件更新
     * {@code status='PENDING' AND (attempt_epoch <=> ?)}；{@code attemptEpoch=null}
     * 不加 epoch 条件（旧行为）。
     */
    @Transactional
    public boolean markInterrupted(String sessionId, String clientMessageId, Long attemptEpoch) {
        if (clientMessageId == null || clientMessageId.isBlank() || !idemProps.isEnabled()) {
            return false;
        }
        UpdateWrapper<ChatMessageIdem> wrapper = new UpdateWrapper<ChatMessageIdem>()
                .eq("client_message_id", clientMessageId)
                .eq("session_id", sessionId)
                .eq("status", ChatMessageIdem.STATUS_PENDING)
                .set("status", ChatMessageIdem.STATUS_FAILED)
                .set("assistant_message_id", null)
                .set("updated_at", LocalDateTime.now());
        if (attemptEpoch != null) {
            wrapper.apply("attempt_epoch <=> {0}", attemptEpoch);
        }
        return idemMapper.update(null, wrapper) > 0;
    }

    /**
     * M6-40：用户停止 → PENDING → INTERRUPTED（可恢复：同键重试从断点续跑）。
     * CV-A3：返回 {@link InterruptOutcome}——flipped 同原布尔语义，attemptEpoch 为
     * CAS 前行上绑定的尝试身份（可 null，供调用方按尝试继续取消链）。
     */
    public InterruptOutcome markTurnInterrupted(String sessionId, String clientMessageId) {
        return markTurnInterrupted(sessionId, clientMessageId, null);
    }

    /**
     * CV-A4：带尝试身份守卫的中断登记——{@code attemptEpoch>0} 时条件含
     * {@code attempt_epoch <=> ?}（异尝试不落 INTERRUPTED，防旧轮重置新轮 PENDING）；
     * {@code attemptEpoch<=0/null} 沿 A3 无 epoch 语义（fail-open）。
     */
    public InterruptOutcome markTurnInterrupted(String sessionId, String clientMessageId,
            Long attemptEpoch) {
        if (clientMessageId == null || clientMessageId.isBlank() || !idemProps.isEnabled()) {
            return new InterruptOutcome(false, null);
        }
        // 断连会中断 Reactor 工作线程；JDBC/Hikari 在 Thread 中断位存在时会拒绝
        // 连接或提前关闭 socket。清理必须短暂清除中断位，完成单条 CAS 后恢复，
        // 否则 PENDING 会永久悬挂并使同键重试持续返回 40904。
        boolean interrupted = Thread.interrupted();
        try {
            ChatMessageIdem row = idemMapper.selectById(clientMessageId);
            Long boundEpoch = row == null ? null : row.getAttemptEpoch();
            UpdateWrapper<ChatMessageIdem> wrapper = new UpdateWrapper<ChatMessageIdem>()
                    .eq("client_message_id", clientMessageId)
                    .eq("session_id", sessionId)
                    .eq("status", ChatMessageIdem.STATUS_PENDING)
                    .set("status", ChatMessageIdem.STATUS_INTERRUPTED)
                    .set("assistant_message_id", null)
                    .set("updated_at", LocalDateTime.now());
            if (attemptEpoch != null && attemptEpoch > 0) {
                wrapper.apply("attempt_epoch <=> {0}", attemptEpoch);
            }
            int updated = idemMapper.update(null, wrapper);
            return new InterruptOutcome(updated > 0, boundEpoch);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** CV-A3：中断 CAS 结果——flipped=是否发生 PENDING→INTERRUPTED；attemptEpoch=行上绑定（可 null）。 */
    public record InterruptOutcome(boolean flipped, Long attemptEpoch) {
    }

    /**
     * CV-A3：绑定尝试身份（幂等 CAS）——仅 PENDING 且 {@code attempt_epoch IS NULL OR
     * attempt_epoch < ?} 的行被绑定，不回退较小 epoch。
     */
    public boolean bindAttempt(String sessionId, String clientMessageId, long attemptEpoch) {
        if (clientMessageId == null || clientMessageId.isBlank() || sessionId == null
                || sessionId.isBlank() || !idemProps.isEnabled()) {
            return false;
        }
        return idemMapper.update(null, new UpdateWrapper<ChatMessageIdem>()
                .eq("client_message_id", clientMessageId)
                .eq("session_id", sessionId)
                .eq("status", ChatMessageIdem.STATUS_PENDING)
                .and(w -> w.isNull("attempt_epoch").or().lt("attempt_epoch", attemptEpoch))
                .set("attempt_epoch", attemptEpoch)
                .set("updated_at", LocalDateTime.now())) > 0;
    }

    /**
     * sendBeacon 预写占位行在流式预检失败时的补偿删除。
     *
     * <p>仅删除 {@code PENDING + user_message_id IS NULL} 的占位行；真实在途轮次
     * 或已完成轮次均不触碰，避免错误请求永久污染幂等表。</p>
     */
    public boolean discardPlaceholder(String sessionId, String clientMessageId) {
        if (clientMessageId == null || clientMessageId.isBlank()
                || sessionId == null || sessionId.isBlank() || !idemProps.isEnabled()) {
            return false;
        }
        return idemMapper.delete(Wrappers.<ChatMessageIdem>lambdaQuery()
                .eq(ChatMessageIdem::getClientMessageId, clientMessageId)
                .eq(ChatMessageIdem::getSessionId, sessionId)
                .eq(ChatMessageIdem::getStatus, ChatMessageIdem.STATUS_PENDING)
                .isNull(ChatMessageIdem::getUserMessageId)) > 0;
    }

    /**
     * M6-42：按会话 + 幂等键查询轮次登记（会话不匹配视为不存在）。
     *
     * <p>供 ChatService.getTurnStatus 恢复重试入口使用；幂等开关关闭时
     * 无登记记录可查，返回 null。</p>
     */
    public ChatMessageIdem findTurn(String sessionId, String clientMessageId) {
        if (clientMessageId == null || clientMessageId.isBlank() || !idemProps.isEnabled()) {
            return null;
        }
        ChatMessageIdem row = idemMapper.selectById(clientMessageId);
        if (row == null || !sessionId.equals(row.getSessionId())) {
            return null;
        }
        return row;
    }

    /**
     * M6-47：查询会话最近一个 INTERRUPTED 轮次（按 updated_at 倒序）。
     *
     * <p>供刷新/重进会话恢复重试入口使用（前端不依赖本地 key）；
     * 新消息终止在途会把旧轮次置 FAILED，因此该查询天然排除
     * "重试已永久消失"的轮次。</p>
     */
    public ChatMessageIdem findLatestInterrupted(String sessionId) {
        if (sessionId == null || sessionId.isBlank() || !idemProps.isEnabled()) {
            return null;
        }
        List<ChatMessageIdem> rows = idemMapper.selectList(
                Wrappers.lambdaQuery(ChatMessageIdem.class)
                        .eq(ChatMessageIdem::getSessionId, sessionId)
                        .eq(ChatMessageIdem::getStatus, ChatMessageIdem.STATUS_INTERRUPTED)
                        .orderByDesc(ChatMessageIdem::getUpdatedAt)
                        .last("LIMIT 1"));
        return rows == null || rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * M6-39：新消息到来时终止同会话其他在途轮次（PENDING → FAILED）。
     *
     * @param excludeClientMessageId 当前新消息自身的幂等键（避免误杀自己）
     * @return 被终止的 clientMessageId 列表（调用方据此写 Redis 中断标记）
     */
    @Transactional
    public List<String> markSessionInterrupted(String sessionId, String excludeClientMessageId) {
        if (sessionId == null) {
            return List.of();
        }
        LambdaQueryWrapper<ChatMessageIdem> wrapper = Wrappers.lambdaQuery(ChatMessageIdem.class)
                .eq(ChatMessageIdem::getSessionId, sessionId)
                .eq(ChatMessageIdem::getStatus, ChatMessageIdem.STATUS_PENDING);
        if (excludeClientMessageId != null && !excludeClientMessageId.isBlank()) {
            wrapper.ne(ChatMessageIdem::getClientMessageId, excludeClientMessageId);
        }
        List<ChatMessageIdem> rows = idemMapper.selectList(wrapper);
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        List<String> keys = new ArrayList<>();
        for (ChatMessageIdem row : rows) {
            row.setStatus(ChatMessageIdem.STATUS_FAILED);
            row.setAssistantMessageId(null);
            row.setUpdatedAt(LocalDateTime.now());
            idemMapper.updateById(row);
            keys.add(row.getClientMessageId());
        }
        return keys;
    }

    /**
     * 保存用户消息；tokens 采用 TextTokens 启发式估算（F27 口径，服务端无 tokenizer）。
     *
     * @return 消息 id（M4-3：幂等登记回填）
     */
    public Long appendUserMessage(String sessionId, String message) {
        return sessionStorePort.appendMessage(sessionId, ChatRole.USER, message, TextTokens.estimate(message));
    }

    /**
     * 保存 AI 响应；tokens 为本次全部 LLM 调用的真实 totalTokens（F27 口径）。
     *
     * <p>AC-1a（L14）：落库后附 M23 per-turn 锚定快照（{@link #snapshotAnchors}）——
     * try-catch 副作用，失败只 WARN，不影响消息 id 返回与主链路。</p>
     *
     * @return 消息 id（M4-3：幂等登记回填）
     */
    public Long appendAssistantMessage(String sessionId, String response, long aiTokens) {
        Long messageId = sessionStorePort.appendMessage(sessionId, ChatRole.ASSISTANT, response, (int) aiTokens);
        snapshotAnchors(sessionId, messageId);
        return messageId;
    }

    /**
     * AC-1a（L14）：M23 per-turn 锚定快照——assistant 消息落库后，把会话当前锚定集
     * （session 上下文=t_chat_session.anchored_itinerary_ids，即轮次完成时的锚定视图，
     * 非最终态）JSON 序列化快照进本消息行 anchored_itinerary_ids 列。
     *
     * <p>P0⑥ 红线：整段 try-catch 副作用——读锚定/序列化/UPDATE 任何异常只 WARN
     * 不上抛，消息落库主链路零阻断；依赖未注入（缺省装配面）或空锚定集
     * （列默认 NULL 即空集语义，S-E5 同值免写先例）时跳过 UPDATE。</p>
     */
    private void snapshotAnchors(String sessionId, Long messageId) {
        if (sessionAnchorStore == null || chatMessageMapper == null || messageId == null) {
            return;
        }
        try {
            List<Long> anchors = sessionAnchorStore.getAnchors(sessionId);
            if (anchors == null || anchors.isEmpty()) {
                return;
            }
            String json = anchorSnapshotMapper.writeValueAsString(anchors);
            chatMessageMapper.update(null, new UpdateWrapper<ChatMessage>()
                    .eq("id", messageId)
                    .set("anchored_itinerary_ids", json));
        } catch (Exception e) {
            log.warn("[Anchor] 消息级锚定快照写入失败（不阻断落库主链路）: messageId={}", messageId, e);
        }
    }

    /** CJ-B4 收编锚（轮一）：管线统一入口——委托 beginTurn（原方法保持 public 不降级，
     *  编排器翻 true 后降级=CK）；幂等态 TurnGate 入 attributes("turnGate")（方案：幂等态入
     *  attributes）。时序锁：beginTurn 既有副作用（同事务追加+登记 PENDING）零改动。 */
    @Override
    public ChatPipelineContext execute(ChatPipelineContext ctx) {
        // CV-F7b（op1）：经独立 Bean 代理调用（自调用失效面消除；循环依赖拆解=
        // Registrar 构造依赖本类，本类对 Registrar 为 optional setter 注入）
        TurnGate gate = beginTurnViaRegistrar(ctx.sessionId(), ctx.userId(),
                ctx.clientMessageId(), ctx.message());
        java.util.Map<String, Object> attrs = new java.util.HashMap<>(ctx.attributes());
        attrs.put("turnGate", gate);
        return ctx.withAttributes(attrs);
    }
}
