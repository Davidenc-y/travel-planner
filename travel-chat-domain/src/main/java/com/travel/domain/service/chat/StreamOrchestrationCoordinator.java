package com.travel.domain.service.chat;

import com.agentic.framework.stream.cancellation.TurnCancellation;
import com.agentic.framework.stream.cancellation.registry.TurnCancellationRegistry;
import com.agentic.framework.stream.cancellation.CancellationTurnStateMachine;
import com.agentic.framework.stream.cancellation.CancellationState;
import com.agentic.framework.stream.cancellation.TurnInterruptedException;
import com.travel.common.exception.BusinessException;
import com.travel.common.exception.ErrorCode;
import com.travel.common.config.ChatIntent;
import com.travel.domain.pipeline.ChatBudgetStep;
import com.travel.domain.pipeline.ChatIntentStep;
import com.travel.domain.pipeline.ChatKnowledgeStep;
import com.travel.domain.pipeline.ChatMemoryStep;
import com.travel.domain.pipeline.ChatPersistenceStep;
import com.travel.domain.pipeline.ChatPreferenceStep;
import com.travel.domain.pipeline.ChatRoutingStep;
import com.travel.domain.service.support.ModelQuotaExceptionSupport;
import com.travel.domain.service.support.ChatPreferenceLogSupport;
import com.agentic.framework.stream.service.executor.ChatStreamExecutor;
import com.agentic.framework.stream.service.executor.ChatProgressListener;
import com.travel.memory.pipeline.ChatBreakpointStore;
import com.travel.memory.pipeline.SessionTurnGateStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * BW-15（附录 A6）：流式编排协调器——runStreamInternal 编排骨架+取消/断点外查循环+
 * 恢复收尾流+前邻 ResumeDecision 助手自 ChatServiceImpl 逐行搬迁（禁改写逻辑；
 * 对外签名/事务边界/日志文案全保）。终态迁移仍走 ChatPersistenceStep（不动）；
 * StreamPreparer（BJ-13a 已提取）与 8 个 Step 类不动。
 */
@Slf4j
@Component
public class StreamOrchestrationCoordinator {

    /** BW-15：全参构造（Spring 装配或宿主惰性自举共用）。 */
    public StreamOrchestrationCoordinator(
            ChatPersistenceStep chatPersistenceStep,
            ChatBreakpointStore breakpointStore,
            com.travel.memory.facade.MemoryFacade memoryFacade,
            ChatRoutingStep chatRoutingStep,
            com.travel.domain.service.chat.ChatAnchorPolicy chatAnchorPolicy,
            com.travel.memory.anchor.ItineraryBriefPort itineraryBriefPort,
            TurnCancellationRegistry cancellationRegistry,
            CancellationTurnStateMachine stateMachine,
            ChatKnowledgeStep chatKnowledgeStep,
            ChatIntentStep chatIntentStep,
            ChatMemoryStep chatMemoryStep,
            com.travel.domain.config.DetourIsolationProperties detourIsolationProperties,
            com.travel.domain.memory.focus.DetourWordMatcher detourWordMatcher,
            com.travel.domain.memory.preference.PreferenceSectionRenderer preferenceSectionRenderer,
            ChatPreferenceStep chatPreferenceStep,
            ChatBudgetStep chatBudgetStep,
            com.travel.domain.memory.focus.AttentionFocusResolver attentionFocusResolver,
            com.travel.domain.memory.SupervisorResultLedger supervisorResultLedger,
            com.travel.domain.pipeline.ChatPipelineOrchestrator pipelineOrchestrator) {
        // BW-audit1：resumeLedgerEnabled 曾误升构造参数致 Spring 无法解析 boolean bean（boot 断）——
        // CM-A6：构造器硬编码 false 行已删（根源清除），bean 路径=字段 @Value 注入、
        // 直构路径=setResumeLedgerEnabled（ChatServiceImpl 既有 @Value 字段）。
        // CK-B2b：编排器注入位（本提交=接线位；stream 相 3..7 双路径切换=二期续做——
        // 步 8 路由流式面（routeStream/tokenSink/resumeSeed 三态）非 ctx.execute 等价面，
        // 相位界裁定披露见状态文件）
        this.pipelineOrchestrator = pipelineOrchestrator;
        this.chatPersistenceStep = chatPersistenceStep;
        this.breakpointStore = breakpointStore;
        this.memoryFacade = memoryFacade;
        this.chatRoutingStep = chatRoutingStep;
        this.chatAnchorPolicy = chatAnchorPolicy;
        this.itineraryBriefPort = itineraryBriefPort;
        this.cancellationRegistry = cancellationRegistry;
        this.stateMachine = stateMachine;
        this.chatKnowledgeStep = chatKnowledgeStep;
        this.chatIntentStep = chatIntentStep;
        this.chatMemoryStep = chatMemoryStep;
        this.detourIsolationProperties = detourIsolationProperties;
        this.detourWordMatcher = detourWordMatcher;
        this.preferenceSectionRenderer = preferenceSectionRenderer;
        this.chatPreferenceStep = chatPreferenceStep;
        this.chatBudgetStep = chatBudgetStep;
        this.attentionFocusResolver = attentionFocusResolver;
        this.supervisorResultLedger = supervisorResultLedger;
    }

    private final ChatPersistenceStep chatPersistenceStep;
    private final ChatBreakpointStore breakpointStore;
    private final com.travel.memory.facade.MemoryFacade memoryFacade;
    private final ChatRoutingStep chatRoutingStep;
    private final com.travel.domain.service.chat.ChatAnchorPolicy chatAnchorPolicy;
    private final com.travel.memory.anchor.ItineraryBriefPort itineraryBriefPort;
    private final TurnCancellationRegistry cancellationRegistry;
    private final CancellationTurnStateMachine stateMachine;
    private final ChatKnowledgeStep chatKnowledgeStep;
    private final ChatIntentStep chatIntentStep;
    private final ChatMemoryStep chatMemoryStep;
    private final com.travel.domain.config.DetourIsolationProperties detourIsolationProperties;
    private final com.travel.domain.memory.focus.DetourWordMatcher detourWordMatcher;
    private final com.travel.domain.memory.preference.PreferenceSectionRenderer preferenceSectionRenderer;
    private final ChatPreferenceStep chatPreferenceStep;
    private final com.travel.domain.memory.SupervisorResultLedger supervisorResultLedger;

    /** CK-B2b：编排器双路径（二期接线位；键 false=旧串调=字节等价）。 */
    private final com.travel.domain.pipeline.ChatPipelineOrchestrator pipelineOrchestrator;

    /** CM-A6：单源化——@Value 字段注入（bean 路径构造后生效）；:69 构造器硬编码 false 行已删=
     *  "开关永不生效"根源清除（该开关自 BW-audit1 起经多批触碰从未生效的反复面终收口）。
     *  直构路径经 {@link #setResumeLedgerEnabled(boolean)} 由 ChatServiceImpl 既有 @Value 字段
     *  赋值=两路径读同一 yml 键（单一事实源；禁构造参数=BW-audit1 boot 断判例）。 */
    @org.springframework.beans.factory.annotation.Value("${travel.chat.supervisor.resume-ledger.enabled:true}")
    private boolean resumeLedgerEnabled = false;

    /** CM-A6：直构路径赋值面（ChatServiceImpl.ensureCoordinator 直构后调用；包可见=同包单测直验）。 */
    void setResumeLedgerEnabled(boolean resumeLedgerEnabled) {
        this.resumeLedgerEnabled = resumeLedgerEnabled;
    }

    /** CO-B1：启动期负证据一次（false=Nacos 压键或旧包暴露面——R-F1 断点续跑不生效的运行时根因
     *  取证位；bean 路径 @Value 注入后触发，直构路径由 setResumeLedgerEnabled 赋值无启动日志）。 */
    @jakarta.annotation.PostConstruct
    void logResumeLedgerStartup() {
        log.info("[ResumeLedger] enabled={}（false=Nacos 压键或旧包暴露面）", resumeLedgerEnabled);
    }

    /** CS-A1b（E-189）：轮次门（可选件；直构路径默认 null→claim=-1 fail-open=纯旧语义）。 */
    private SessionTurnGateStore turnGateStore;

    /** CS-A1b（E-189）：轮次门——bean 路径 Spring 注入；直构路径 null→claim=-1 fail-open（同 resumeLedger 可选件语义）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setTurnGateStore(SessionTurnGateStore turnGateStore) {
        this.turnGateStore = turnGateStore;
    }

    /** CW 审计修复（CW-J2 时序倒置+泄漏根除）：在步骤 8 完成后 drain 工具检索 docId 并合并到 budget span；finally 兜底清零。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.travel.domain.agent.support.ToolDocIdLedger toolDocIdLedger;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.travel.common.trace.SpanCollector spanCollector;

    /** CS-C1：用户级配额记账（可选件；null=跳过记账，修订⑩同款可选语义）。 */
    private com.travel.domain.service.quota.UserQuotaService userQuotaService;

    /** CS-C1：轮末记账——bean 路径 Spring 注入；直构路径 null→跳过记账（可选件语义）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setUserQuotaService(com.travel.domain.service.quota.UserQuotaService userQuotaService) {
        this.userQuotaService = userQuotaService;
    }


    private final ChatPreferenceLogSupport chatPreferenceLogSupport = new ChatPreferenceLogSupport();
    private final ChatBudgetStep chatBudgetStep;
    private final com.travel.domain.memory.focus.AttentionFocusResolver attentionFocusResolver;

    /** T-5c：结果台账门控（原 ChatServiceImpl 字段形态逐字——默认关=E-33 纯净；由宿主构造传入）。 */

    /** T-5c：子代理结果台账（optional 注入，null=零决策零注入）。 */


        /** BW-15：轮次状态迁移断言（stateMachine 缺席时静默=原 ChatServiceImpl 形态逐字）。 */
    private void assertTurnTransition(CancellationState from, CancellationState to) {
        if (stateMachine != null) {
            stateMachine.assertTransition(from, to);
        }
    }

    /** BW-15：中断因由判定（原 ChatServiceImpl 形态逐字）。 */
    private static boolean isInterruptedCause(Throwable e) {
        Throwable cur = e;
        int depth = 0;
        while (cur != null && depth < 16) {
            if (cur instanceof InterruptedException
                    || cur instanceof io.lettuce.core.RedisCommandInterruptedException) {
                return true;
            }
            cur = cur.getCause();
            depth++;
        }
        return false;
    }

    /**
     * CS-A1（#17）：中断终态标记前置 epoch 位移判定（迟到 finalize 守卫）。
     *
     * <p>窄窗竞态：旧轮 catch(TurnInterruptedException) 收尾时新尝试已同键重试
     * （epoch INCR 领号更大=SessionTurnGateStore.isDisplaced=true），旧轮 CAS
     * PENDING→INTERRUPTED 会把新轮刚复用的标记重置。守卫：isDisplaced=true →
     * 跳过终态标记仅记日志（新尝试拥有幂等键）；未位移（含 store 缺席/claim=-1
     * fail-open）照旧标记=旧语义。中断链家族终结判据（第四触）：本守卫=类级修复，
     * 审计段实弹后再现同族竞态→升级设计级重构（单写者轮次状态机），禁再落个例补丁。</p>
     */
    private void markTurnInterruptedIfCurrent(String sessionId, String clientMessageId, long turnEpoch) {
        if (turnGateStore != null && turnGateStore.isDisplaced(sessionId, turnEpoch)) {
            log.warn("[ChatInterrupt] 迟到 finalize：epoch 已被更新轮次取代，跳过 INTERRUPTED 标记: sessionId={}, key={}",
                    sessionId, clientMessageId);
            return;
        }
        // CV-A4（E-188）：带尝试守卫的条件更新——异尝试不落 INTERRUPTED（防旧轮重置新轮 PENDING）
        ChatPersistenceStep.InterruptOutcome outcome = chatPersistenceStep.markTurnInterrupted(
                sessionId, clientMessageId, turnEpoch > 0 ? Long.valueOf(turnEpoch) : null);
        if (!outcome.flipped()) {
            log.warn("[TurnFinalize] 尝试已失效，跳过终态: sessionId={}, key={}", sessionId, clientMessageId);
        }
    }

/**
     * T-5c：三路决策纯函数——断点不在=stale-skipped（非重试轮，不注入）；
     * 断点在+台账空=full-rerun（冻结上下文整图重跑=现状行为）；断点在+台账非空=seeded。
     * 包级 static=单测直连。
     */

    public ChatStreamExecutor.ChatStreamResult runStreamInternal(
            ChatStreamExecutor.ChatStreamPrepared prepared, ChatProgressListener listener) {
        // CV-H7b：相位提取——准备段（原 212-241 行区间纯提取；行为等价）
        TurnPreparation prep = extractPreparation(prepared, listener);
        java.util.List<Long> anchorIds = prep.anchorIds();
        ChatServiceImpl.PreferenceConflict preferenceConflict = prep.preferenceConflict();
        String sessionId = prep.sessionId();
        String message = prep.message();
        Long userId = prep.userId();
        String clientMessageId = prep.clientMessageId();
        ChatProgressListener l = prep.listener();
        long turnEpoch = prep.turnEpoch();
        TurnCancellation cancellation = prep.cancellation();
        CancellationState turnState = prep.turnState();
        try {
            // M6-36：重试先清除旧中断标记，避免恢复时被残留标记再次取消
            breakpointStore.clearInterrupt(clientMessageId);

            // CV 审计（R-4 余面）：中段/尾段相位提取（原 228-464 / 537-559 / 562-620 / 627-686 行区间；
            // 纯提取行为等价——语句序与副作用序不变，turnState 迁移语句留守本方法供 catch 面读取）
            AssembledContext ctx = resumeOrAssemble(prep, prepared);
            ChatIntent intent = ctx.intent();
            String composed = ctx.composed();
            List<Map<String, Object>> sessionHits = ctx.sessionHits();
            preferenceConflict = ctx.preferenceConflict(); // 组装分支内可能改写（准备段初值为起点）

            // M6-36/40：路由前检查中断（Redis 标记 + 本地取消令牌）
            if (breakpointStore.isInterrupted(clientMessageId, turnEpoch) || cancellation.isCancelled()) {
                // MI-4：取消链状态接线——收到广播=CANCEL_REQUESTED
                assertTurnTransition(turnState, CancellationState.CANCEL_REQUESTED);
                turnState = CancellationState.CANCEL_REQUESTED;
                throw new TurnInterruptedException("轮次已中断");
            }

            l.onThinking("routing", "正在生成回答…");
            // T-5c：恢复注入三路决策（台账仅流式路径捕获，种子仅流式路径消费——
            // NOOP 阻塞路径按设计 full-rerun，见 SupervisorGraphExecutor 降级注明）
            java.util.Map<String, String> resumeSeed = null;
            if (resumeLedgerEnabled && supervisorResultLedger != null
                    && l != ChatProgressListener.NOOP) {
                ChatServiceImpl.ResumeDecision decision = ChatServiceImpl.decideResume(
                        !breakpointStore.loadBreakpoint(sessionId, clientMessageId).isEmpty(),
                        supervisorResultLedger.loadAll(sessionId, clientMessageId));
                if ("seeded".equals(decision.decision())) {
                    resumeSeed = decision.seed();
                    log.info("[ResumeLedger] decision=seeded keys={} sessionId={}",
                            resumeSeed.keySet(), sessionId);
                } else if ("full-rerun".equals(decision.decision())) {
                    log.info("[ResumeLedger] decision=full-rerun reason=断点在台账空（整图重跑=现状行为）: sessionId={}",
                            sessionId);
                } else {
                    log.debug("[ResumeLedger] decision=stale-skipped reason=断点不在（非重试轮）: sessionId={}",
                            sessionId);
                }
            } else {
                // CO-B1：负证据门（false 分支 DEBUG 防每请求刷屏；启动期一次 INFO 见
                // logResumeLedgerStartup——false=Nacos 压键或旧包暴露面）
                log.debug("[ResumeLedger] decision=gate-off enabled={} ledgerNull={} noopListener={} sessionId={}",
                        resumeLedgerEnabled, supervisorResultLedger == null,
                        l == ChatProgressListener.NOOP, sessionId);
            }
            if (resumeSeed != null) {
                composed = ChatService.insertResumeSection(composed, resumeSeed);
            }
            // M3-17/M6：步骤 8 路由（意图分派 recall/direct/supervisor；语义同 F85/F64/F27）
            // M6：JSON 路径（NOOP listener）保持阻塞式 route() 行为逐字等价；
            // 流式路径走 routeStream()——直答/回顾真 token 流，规划分块流。
            ChatRoutingStep.StreamRouteResult routed;
            if (l == ChatProgressListener.NOOP) {
                ChatRoutingStep.RouteResult blocking =
                        chatRoutingStep.route(intent, composed, userId, sessionId,
                                sessionHits, cancellation);
                // T-2：5 参构造透传 writtenItineraryId（原 4 参兼容构造丢弃该 id——
                // JSON 路径 auto-anchor/preferenceSync/itineraryId 填充此前恒 null）
                routed = new ChatRoutingStep.StreamRouteResult(blocking.response(),
                        blocking.aiTokens(), blocking.fallback(), false,
                        blocking.writtenItineraryId(), blocking.fallbackReason());
            } else {
                routed = resumeSeed == null
                        ? chatRoutingStep.routeStream(intent, composed, userId, sessionId,
                                sessionHits, cancellation, l::onToken, l::onThinking, null,
                                clientMessageId)
                        : chatRoutingStep.routeStream(intent, composed, userId, sessionId,
                                sessionHits, cancellation, l::onToken, l::onThinking, resumeSeed,
                                clientMessageId);
            }
            String response = routed.response();
            long aiTokens = routed.aiTokens();
            // CW 审计修复（CW-J2）：步骤 8（ChatRoutingStep/AttractionFilterAgent）结束后 drain 工具检索 docId 并合并进 budget span
            if (toolDocIdLedger != null && com.agentic.framework.trace.core.TraceContext.active()) {
                String rid = com.agentic.framework.trace.core.TraceContext.current().requestId;
                List<String> toolIds = toolDocIdLedger.drain(rid);
                if (!toolIds.isEmpty() && spanCollector != null) {
                    spanCollector.mergeBudgetToolDocIds(rid, toolIds);
                }
            }

            // M6-36/40：路由后、落库前再次检查中断（在途 LLM 已消耗，但不再落库）
            if (breakpointStore.isInterrupted(clientMessageId, turnEpoch) || cancellation.isCancelled()) {
                // MI-4：取消链状态接线——收到广播=CANCEL_REQUESTED
                assertTurnTransition(turnState, CancellationState.CANCEL_REQUESTED);
                turnState = CancellationState.CANCEL_REQUESTED;
                throw new TurnInterruptedException("轮次已中断");
            }

            Long assistantMessageId = persistOutcome(sessionId, clientMessageId, turnEpoch, userId, l, routed);

            // M25（E4 收尾）：conflict 于 gate 块内计算（见 preferenceConflictOf 赋值）
            Long routedItineraryId = autoAnchorFirstItineraryIfEligible(userId, sessionId, anchorIds, routed);
            ChatServiceImpl.PreferenceSync preferenceSync = resolvePreferenceSync(userId, routedItineraryId);
            // M28-15：done 回写载荷取证（与"本轮偏好标签"日志成对——两行即可定位
            // 断点在"前端未发"还是"回写未生成"还是"前端未消费"）
            log.info("[ChatPreference] 回写载荷: {}", preferenceSync);
            // MI-4：取消链终局接线——正常完成=COMPLETED
            assertTurnTransition(turnState, CancellationState.COMPLETED);
            turnState = CancellationState.COMPLETED;
            java.util.Map<String, Object> doneExtras = assembleDoneExtras(preferenceConflict, preferenceSync,
                    routedItineraryId, response, routed);
            // CW-F6（#141）：本轮锚定集为空且未写回 → done 帧标记 anchorCleared: true（供前端清会话级 destination 标签）
            if (routedItineraryId == null && (anchorIds == null || anchorIds.isEmpty())) {
                java.util.Map<String, Object> mutable = doneExtras == null
                        ? new java.util.LinkedHashMap<>() : new java.util.LinkedHashMap<>(doneExtras);
                mutable.put("anchorCleared", true);
                doneExtras = mutable;
            }
            return new ChatStreamExecutor.ChatStreamResult(
                    response, aiTokens, routed.fallback(),
                    assistantMessageId, prepared.sessionTitle(),
                    doneExtras);
        } catch (TurnInterruptedException e) {
            // M6-36/46：中断终止——不落库 assistant 回答。
            // 幂等状态：PENDING→INTERRUPTED（用户停止可恢复；覆盖 SSE abort 与
            // interruptTurn 的竞态——谁先到都收敛为 INTERRUPTED，刷新后可重试）；
            // 已是 FAILED（新消息终止在途 markSessionInterrupted 先行）保持不变，
            // 保证"重试按钮永久消失"语义。
            // MI-4：取消链终局接线——中断=CANCELLED（RUNNING 先经 CANCEL_REQUESTED，
            // 用户停止语义两步均合法；非法迁移抛 IllegalStateException → 上报）
            if (turnState == CancellationState.RUNNING) {
                assertTurnTransition(turnState, CancellationState.CANCEL_REQUESTED);
                turnState = CancellationState.CANCEL_REQUESTED;
            }
            assertTurnTransition(turnState, CancellationState.CANCELLED);
            turnState = CancellationState.CANCELLED;
            // CS-A1（#17）：迟到 finalize 守卫——epoch 已被更新轮次取代（新尝试同键重试
            // 领号更大）时跳过 INTERRUPTED 标记，防旧轮 CAS 重置新轮 PENDING（窄窗 <1s 竞态）
            markTurnInterruptedIfCurrent(sessionId, clientMessageId, turnEpoch);
            log.warn("[ChatInterrupt] 轮次已中断，跳过落库: key={}", clientMessageId);
            throw e;
        } catch (Exception e) {
            // M7-8：轮次取消（前端停止/断连）会中断 boundedElastic 工作线程，Lettuce
            // Redis 命令随即抛 RedisCommandInterruptedException。这是“预期取消”而非
            // 业务失败：恢复中断标记并按 TurnInterruptedException 处理（置 INTERRUPTED、
            // 不落库、WARN），避免被误判 FAILED 或产生误导性 ERROR。
            if (isInterruptedCause(e)) {
                Thread.currentThread().interrupt();
                // 注意：本 catch 内抛出的异常不会再被上方 catch(TurnInterruptedException)
                // 捕获，因此在这里直接完成中断登记与日志
                // MI-4：取消链终局接线——中断=CANCELLED（RUNNING 先经 CANCEL_REQUESTED，
                // 用户停止语义两步均合法；非法迁移抛 IllegalStateException → 上报）
                if (turnState == CancellationState.RUNNING) {
                    assertTurnTransition(turnState, CancellationState.CANCEL_REQUESTED);
                    turnState = CancellationState.CANCEL_REQUESTED;
                }
                assertTurnTransition(turnState, CancellationState.CANCELLED);
                turnState = CancellationState.CANCELLED;
                // CS-A1（#17）：同守卫覆盖（Redis 命令中断=中断终态第二形态）
                markTurnInterruptedIfCurrent(sessionId, clientMessageId, turnEpoch);
                // M10-2d：预期取消的重复 WARN 收敛为 DEBUG（功能不受影响；
                // 同键取消/重试语义由 TurnInterruptedException + INTERRUPTED 状态负责）
                log.debug("[ChatInterrupt] Redis 命令被线程中断，按轮次取消处理: sessionId={}, key={}",
                        sessionId, clientMessageId);
                throw new TurnInterruptedException("Redis 命令被中断（轮次取消）");
            }
            // BU-1（E-111 三分）：模型限流（HTTP 429 状态级）→40301——消息=
            // ErrorCode.RATE_LIMITED 原样（不加模型名前缀，模型名进日志）；先于
            // 额度判定：429 错误体含 quota 字样（DashScope Throttling.RateQuota）
            // 禁入额度类绊线（BT 批实弹根因：限流误判额度杀 95% 完成轮）。
            // CV-H7b：相位提取——异常分类面（原 739-763 行区间纯提取；行为等价）
            classifyStreamFailure(e, sessionId, clientMessageId, turnEpoch, prepared); // 特例分支内抛；其余落 FAILED 后原样重抛
            throw e;
        } finally {
            // CS-A2：条件移除——仅当 map 仍持本轮实例（新尝试已替换时不误删新令牌；NOOP 实例 remove(key,NOOP)=false 无害）
            cancellationRegistry.remove(clientMessageId, cancellation);
            // CW 审计修复（CW-J2 泄漏兜底）：任何异常/中断/默认关闭态下均清零本请求工具 docId 台账
            if (toolDocIdLedger != null && com.agentic.framework.trace.core.TraceContext.active()) {
                toolDocIdLedger.drain(com.agentic.framework.trace.core.TraceContext.current().requestId);
            }
        }
    }

    /** 中段产物（断点恢复 / 上下文组装两分支的共享出口；只承载值，无行为）。 */
    private record AssembledContext(ChatIntent intent, String composed, String profileContext,
                                    String historySection, int inputTokens, String candidates,
                                    List<Map<String, Object>> sessionHits,
                                    ChatServiceImpl.PreferenceConflict preferenceConflict) {
    }

    /** CV 审计（R-4 余面）：中段提取——断点恢复或上下文组装（原 runStreamInternal 228-464 行区间纯提取。
     *  CK-B2b 相编排/旧串调两分支、冲突口径指令、知识检索完成事件、组装日志与断点快照逐字保留；
     *  preferenceConflict 以准备段初值为起点（组装分支内改写）=行为等价）。 */
    private AssembledContext resumeOrAssemble(TurnPreparation prep,
            ChatStreamExecutor.ChatStreamPrepared prepared) {
        List<Long> anchorIds = prep.anchorIds();
        String sessionId = prep.sessionId();
        String message = prep.message();
        Long userId = prep.userId();
        String clientMessageId = prep.clientMessageId();
        ChatProgressListener l = prep.listener();
        ChatServiceImpl.PreferenceConflict preferenceConflict = prep.preferenceConflict();

        ChatIntent intent;
        String profileContext;
        String historySection;
        String composed;
        int inputTokens;
        String candidates;
        List<Map<String, Object>> sessionHits;

        // M6-36：断点恢复——跳过步骤 3~7，直达路由（复用已组装上下文）
        Map<String, Object> breakpoint = breakpointStore.loadBreakpoint(sessionId, clientMessageId);
        if (!breakpoint.isEmpty()) {
            l.onThinking("resume", "正在从断点恢复…");
            intent = ChatIntent.valueOf(String.valueOf(breakpoint.get("intent")));
            // CW-F3（#137）：断点恢复跳过 ChatIntentStep → 显式回填 trace 身份与路径
            com.travel.domain.pipeline.ChatIntentStep.fillTraceIdentity(userId, sessionId, intent);
            if (com.agentic.framework.trace.core.TraceContext.active()) {
                com.agentic.framework.trace.core.TraceContext.current().addPath("resume");
            }
            composed = (String) breakpoint.get("composed");
            sessionHits = ChatServiceImpl.castSessionHits(breakpoint.get("sessionHits"));
            profileContext = (String) breakpoint.get("profileContext");
            historySection = (String) breakpoint.get("historySection");
            inputTokens = breakpoint.get("inputTokens") == null
                    ? 0 : ((Number) breakpoint.get("inputTokens")).intValue();
            candidates = (String) breakpoint.get("candidates");
        } else {
            l.onThinking("preference", "正在分析您的偏好…");
            // M23（E3）：DETOUR 闸门（默认关）——detour 轮跳过偏好落库/会话切片，
            // 主线记忆不被偶然偏移污染（闸门 1/2；观察日志见 [ChatFocus]）
            boolean detourSkip = detourIsolationProperties.isEnabled()
                    && detourWordMatcher.isLikelyDetour(message);
            if (detourSkip) {
                log.info("[ChatFocus] DETOUR 隔离生效: sessionId={}, profileSkip={}, sliceSkip={}",
                        sessionId, detourIsolationProperties.isProfileSkip(),
                        detourIsolationProperties.isSliceSkip());
            }
            // M27（S5/E3 观测支撑）：隔离生效标记进 trace（callPath 编码；开关关时不记录）
            if (detourSkip) {
                com.agentic.framework.trace.core.TraceContext.Holder traceHolder =
                        com.agentic.framework.trace.core.TraceContext.current();
                if (traceHolder != null) {
                    traceHolder.detourSkipped = true;
                }
            }
            // CK-B2b 二期：下游产物声明上提（双分支共享；旧分支原声明改赋值=语法适配披露）
            boolean summaryUsed;
            boolean summaryTriggered;
            int turns;
            int totalHistoryTokens;
            boolean anchorBasedConflict;
            if (pipelineOrchestrator != null && pipelineOrchestrator.isEnabled()) {
                // CK-B2b 二期：stream 相编排分支——3..7 相位化（步 8 路由流式面非 ctx
                // 等价面=宿主串调，相界裁定见状态文件 R8）；detour 门/focus/锚段/偏好段
                // 渲染等门面逻辑保持宿主侧逐字镜像（禁内联进 Step）；budget 经 ctx
                // B2a 扩展字段（withAnchorSection/withAnchorIds/withPreferenceSection/
                // withQuerySuffix）=与旧 compose 十参同面
                com.travel.domain.pipeline.ChatPipelineContext sctx =
                        new com.travel.domain.pipeline.ChatPipelineContext(userId, sessionId,
                                clientMessageId, message, null, null, null, null, null, null,
                                null, anchorIds, null, null, null);
                if (!(detourSkip && detourIsolationProperties.isProfileSkip())) {
                    sctx = pipelineOrchestrator.run(sctx, 3, 3);
                }
                l.onThinking("knowledge", "正在整理会话知识…");
                if (!(detourSkip && detourIsolationProperties.isSliceSkip())) {
                    sctx = pipelineOrchestrator.run(sctx, 4, 4);
                }
                l.onThinking("intent", "正在理解您的意图…");
                sctx = pipelineOrchestrator.run(sctx, 5, 6);
                intent = sctx.intent();
                ChatMemoryStep.MemoryContext memory = sctx.memory();
                profileContext = memory.profileContext();
                historySection = memory.historySection();
                summaryUsed = memory.summaryUsed();
                summaryTriggered = memory.summaryTriggered();
                turns = memory.turns();
                totalHistoryTokens = memory.totalHistoryTokens();
                l.onThinking("budget", "正在组装上下文…");
                var focus = attentionFocusResolver.resolve(intent, message);
                log.info("[ChatFocus] sessionId={}, intent={}, focus={}, anchorCount={}",
                        sessionId, intent, focus, anchorIds.size());
                com.agentic.framework.trace.core.TraceContext.Holder traceHolder =
                        com.agentic.framework.trace.core.TraceContext.current();
                if (traceHolder != null) {
                    traceHolder.focusKind = focus.name();
                }
                if (!anchorIds.isEmpty()) {
                    chatAnchorPolicy.persistAnchors(memoryFacade, userId, sessionId, anchorIds);
                }
                String anchorSection = memoryFacade.renderAnchorSection(userId, anchorIds);
                com.travel.common.dto.PreferenceTagsDTO preferences =
                        ChatTurnRequest.preferencesFromMap(prepared.preferences());
                log.info("[ChatPreference] 本轮偏好标签: {}", chatPreferenceLogSupport.preferenceSummary(preferences));
                String preferenceSection = preferenceSectionRenderer.render(
                        preferences,
                        anchorBriefsDestination(anchorSection));
                if (preferences != null && Boolean.TRUE.equals(preferences.getRemember())) {
                    chatPreferenceStep.saveStructuredTags(userId, preferences);
                }
                preferenceConflict = preferenceConflictOf(preferences, anchorSection);
                anchorBasedConflict = preferenceConflict != null;
                if (preferenceConflict == null && preferences != null
                        && preferences.getDestination() != null
                        && !preferences.getDestination().isBlank()) {
                    preferenceConflict = conflictAgainstSessionItinerary(
                            userId, sessionId, preferences.getDestination());
                }
                sctx = sctx.withAnchorSection(anchorSection).withAnchorIds(anchorIds)
                        .withPreferenceSection(preferenceSection)
                        .withQuerySuffix(preferenceSectionRenderer.querySuffix(preferences));
                sctx = pipelineOrchestrator.run(sctx, 7, 7);
                ChatBudgetStep.BudgetContext budget = sctx.budget();
                composed = budget.composed();
                inputTokens = budget.inputTokens();
                profileContext = budget.profileContext();
                historySection = budget.historySection();
                candidates = budget.candidates();
                sessionHits = budget.sessionHits();
            } else {
            // M3-12：步骤 3 偏好（确定性偏好保存；语义同 F71）
            if (!(detourSkip && detourIsolationProperties.isProfileSkip())) {
                chatPreferenceStep.saveIfPreference(userId, message);
            }
            l.onThinking("knowledge", "正在整理会话知识…");
            // M3-13：步骤 4 知识（切片+异步写入；语义同 Phase C/F78 C1）
            if (!(detourSkip && detourIsolationProperties.isSliceSkip())) {
                chatKnowledgeStep.writeUserMessageAsync(sessionId, message);
            }
            l.onThinking("intent", "正在理解您的意图…");
            // M3-14：步骤 5 意图（分类+追溯填充；语义同 F85/F89）
            intent = chatIntentStep.classify(sessionId, userId, message);

            l.onThinking("memory", "正在回顾会话记忆…");
            // M3-15：步骤 6 记忆（画像+历史/摘要组装；语义同 F50/F55/F57/F60）
            ChatMemoryStep.MemoryContext memory = chatMemoryStep.assemble(userId, sessionId);
            profileContext = memory.profileContext();
            historySection = memory.historySection();
            summaryUsed = memory.summaryUsed();
            summaryTriggered = memory.summaryTriggered();
            turns = memory.turns();
            totalHistoryTokens = memory.totalHistoryTokens();
            l.onThinking("budget", "正在组装上下文…");
            // M3-16：步骤 7 预算（检索注入+组装+四档预算兜底；语义同 F63/F66/F78/F83/F85）
            // M23b（E3，P-F 第一阶段）：焦点判定（观测模式——仅结构化日志，三闸门隔离待观测期达标）
            var focus = attentionFocusResolver.resolve(intent, message);
            log.info("[ChatFocus] sessionId={}, intent={}, focus={}, anchorCount={}",
                    sessionId, intent, focus, anchorIds.size());
            // M27（S5/E3 观测支撑）：焦点判定进 trace（callPath 编码，供达标检查脚本/看板量化）
            com.agentic.framework.trace.core.TraceContext.Holder traceHolder =
                    com.agentic.framework.trace.core.TraceContext.current();
            if (traceHolder != null) {
                traceHolder.focusKind = focus.name();
            }
            // M23（E1）：锚定段渲染（空集→空段不注入）；切片过滤在 BudgetStep 内按 anchorIds 执行
            // M28-13：消息携带锚定（含新会话首条消息的预选草稿）→ 持久化为服务端锚定
            // （用户显式选择=持续意图；幂等——与现值一致时无额外写放大）
            if (!anchorIds.isEmpty()) {
                chatAnchorPolicy.persistAnchors(memoryFacade, userId, sessionId, anchorIds);
            }
            String anchorSection = memoryFacade.renderAnchorSection(userId, anchorIds);
            // M23b（E4）：偏好段渲染（含与锚定目的地的冲突提示行）+ 检索 query 偏好拼接
            com.travel.common.dto.PreferenceTagsDTO preferences =
                    ChatTurnRequest.preferencesFromMap(prepared.preferences());
            // M28-14：偏好标签到达性观测（一条 INFO 即可判定前端是否携带——
            // 2026-09-08 19:49/19:52 实测"无偏好段"取证曾需反复排查）
            log.info("[ChatPreference] 本轮偏好标签: {}", chatPreferenceLogSupport.preferenceSummary(preferences));
            String preferenceSection = preferenceSectionRenderer.render(
                    preferences,
                    anchorBriefsDestination(anchorSection));
            // M25（E4 收尾）："记住为长期偏好"——用户显式勾选才落画像（合并语义）
            if (preferences != null && Boolean.TRUE.equals(preferences.getRemember())) {
                chatPreferenceStep.saveStructuredTags(userId, preferences);
            }
            // M25（E4 收尾）：目的地冲突确定性信号（渲染器已附提示行；此处结构化供前端卡片）
            preferenceConflict = preferenceConflictOf(preferences, anchorSection);
            anchorBasedConflict = preferenceConflict != null;
            // M28-4：无锚定时的回退比对——偏好目的地 vs 会话最新行程目的地
            // （用户手动改城市后的可见性；仅卡片信号，不注入口径 guidance——
            //  无锚定场景本轮实际沿用会话行程，"按偏好处理"口径不成立）
            if (preferenceConflict == null && preferences != null
                    && preferences.getDestination() != null
                    && !preferences.getDestination().isBlank()) {
                preferenceConflict = conflictAgainstSessionItinerary(
                        userId, sessionId, preferences.getDestination());
            }
            ChatBudgetStep.BudgetContext budget = chatBudgetStep.compose(sessionId, userId, intent,
                    message, profileContext, historySection, anchorSection, anchorIds,
                    preferenceSection, preferenceSectionRenderer.querySuffix(preferences));
            composed = budget.composed();
            inputTokens = budget.inputTokens();
            profileContext = budget.profileContext();
            historySection = budget.historySection();
            candidates = budget.candidates();
            sessionHits = budget.sessionHits();
            } // CK-B2b 二期：旧串调分支闭合（冲突 guidance/log/snapshot=双分支共享原语句）

            // M28-2：偏好-锚定冲突的"回答可见性"——冲突且本轮是规划/改规划时，
            // 注入确定性口径说明指令，要求回答开头向用户解释锚定与偏好不一致及处理依据
            // （操作受限原因/修复依据可见；CHAT/FUNCTIONAL 直答轮不注入，避免答非所问）
            if (anchorBasedConflict
                    && (intent == ChatIntent.PLANNING || intent == ChatIntent.REFINE)) {
                composed = composed + "\n" + conflictAnswerGuidance(
                        preferenceConflict.preferredDestination(),
                        preferenceConflict.anchoredDestination());
            }

            // CR-A2：知识检索完成计数事件（双面汇聚点——resume/normal 两分支 candidates/sessionHits
            // 均已就绪；精确候选数=candidates JSON 数组长，解析失败/空=回退 sessionHits.size() 如实表述）
            int knowledgeCandidateCount = -1;
            try {
                if (candidates != null && !candidates.isBlank() && !"[]".equals(candidates.trim())) {
                    com.fasterxml.jackson.databind.JsonNode candidateArray = com.travel.common.util.JsonUtils
                            .getMapper().readTree(candidates);
                    if (candidateArray != null && candidateArray.isArray()) {
                        knowledgeCandidateCount = candidateArray.size();
                    }
                }
            } catch (Exception candidateParseFailure) {
                // 候选 JSON 不可解析→回退会话命中计数（如实表述）
            }
            if (knowledgeCandidateCount >= 0) {
                l.onThinking("knowledge", "知识检索完成，" + knowledgeCandidateCount + " 条候选");
            } else {
                l.onThinking("knowledge", "知识检索完成，会话命中 "
                        + (sessionHits == null ? 0 : sessionHits.size()) + " 条");
            }
            log.info("聊天输入组装完成: 总长度={}, 含画像={}, 含历史={}, 含摘要={}, 摘要触发={}, 历史轮数={}, 全量历史token={}, 注入token={}, 含知识库候选={}",
                    composed.length(), !profileContext.isBlank(), !historySection.isBlank(),
                    summaryUsed, summaryTriggered, turns, totalHistoryTokens, inputTokens,
                    !"[]".equals(candidates));

            // M6-36：进入路由前保存断点快照（中断后可从此处恢复）
            Map<String, Object> snapshot = new LinkedHashMap<>();
            snapshot.put("intent", intent.name());
            snapshot.put("composed", composed);
            snapshot.put("sessionHits", sessionHits);
            snapshot.put("profileContext", profileContext);
            snapshot.put("historySection", historySection);
            snapshot.put("inputTokens", inputTokens);
            snapshot.put("candidates", candidates);
            breakpointStore.saveBreakpoint(sessionId, clientMessageId, snapshot);
        }
        return new AssembledContext(intent, composed, profileContext, historySection, inputTokens,
                candidates, sessionHits, preferenceConflict);
    }

    /** CV 审计（R-4 余面）：尾段提取——落库与终态登记（原 537-559 行区间纯提取：assistant 落库、
     *  按路由成败登记幂等终态、轮末记账、非流式路径 onResponse）。 */
    private Long persistOutcome(String sessionId, String clientMessageId, long turnEpoch, Long userId,
            ChatProgressListener l, ChatRoutingStep.StreamRouteResult routed) {
        String response = routed.response();
        long aiTokens = routed.aiTokens();
        // M3-18：步骤 9 落库（AI 响应保存；语义同 F27）
        Long assistantMessageId = chatPersistenceStep.appendAssistantMessage(sessionId, response, aiTokens);

        // M4-3：按路由成败登记幂等终态（兜底文案→FAILED，真实回答→COMPLETED）
        // CV-A4：finalize 全部经尝试守卫（turnEpoch<=0=fail-open 传 null 沿旧行为）
        if (routed.fallback()) {
            chatPersistenceStep.failTurn(clientMessageId,
                    turnEpoch > 0 ? Long.valueOf(turnEpoch) : null);
        } else {
            chatPersistenceStep.completeTurn(clientMessageId, assistantMessageId,
                    turnEpoch > 0 ? Long.valueOf(turnEpoch) : null);
        }
        // CS-C1：轮末记账（best-effort 粗粒度：中断轮在上方 :513 检查点抛出不达此处=不计量；
        // aiTokens=routed 产物局部可达处，failTurn/completeTurn 分支同形；null=可选件跳过）
        if (userQuotaService != null) {
            userQuotaService.recordUsage(userId, aiTokens);
        }

        // M6：真 token 流已在路由阶段逐增量输出，避免重复发送完整回答；
        // 规划/兜底路径在此统一 onResponse，由传输层分块。
        if (!routed.streamed()) {
            l.onResponse(response);
        }
        return assistantMessageId;
    }

    /** CV 审计（R-4 余面）：尾段提取——会话首个生成行程的自动锚定（原 562-579 行区间纯提取）。 */
    private Long autoAnchorFirstItineraryIfEligible(Long userId, String sessionId, List<Long> anchorIds,
            ChatRoutingStep.StreamRouteResult routed) {
        // M23（P-D）→M28-4：会话首个生成行程"自动锚定"（用户心智模型：初始规划即本会话基准；
        // 原"询问卡"在该场景冗余——已默认锚定，后续轮 getAnchors 非空不再触发。
        // 询问卡载荷/前端卡片保留为兼容死代码，不再发送）
        Long routedItineraryId = routed == null ? null : routed.writtenItineraryId();
        ChatServiceImpl.AnchorSuggestion suggestion = null;
        if (routedItineraryId != null
                && chatAnchorPolicy.shouldAutoAnchor(anchorIds) // M28-13：用户已显式携带锚定（含新会话预选）时不被新行程覆盖
                // CE-C2（D3）消费侧防御：经有效性过滤的锚定判定（replaceAnchors 自带 briefOf
                // 过滤+S-E5 同值跳写——陈旧锚就地清理，干净集空=自动锚定正确重新武装）
                && memoryFacade.replaceAnchors(userId, sessionId,
                        memoryFacade.getAnchors(sessionId)).isEmpty()
                && isSessionFirstItinerary(routedItineraryId,
                        itineraryBriefPort.findSessionItineraryIds(sessionId))) {
            chatAnchorPolicy.persistAnchors(memoryFacade, userId, sessionId,
                    java.util.List.of(routedItineraryId));
            log.info("[SessionAnchor] 会话首个行程已自动锚定: sessionId={}, itineraryId={}",
                    sessionId, routedItineraryId);
        }
        return routedItineraryId;
    }

    /** CV 审计（R-4 余面）：尾段提取——本轮有效约束回写载荷（原 580-620 行区间纯提取；HF-1 有界重试）。 */
    private ChatServiceImpl.PreferenceSync resolvePreferenceSync(Long userId, Long routedItineraryId) {
        // M26-F3：本轮有效约束回写——回写成功后从行程约束列构建（含 F1 更新后的 budget/days；
        // M28-3：含 start_date——聊天建行程/改签时从 routePlan 首日提取）
        // M28-12：含 interests（行程 interests 列）；filter 补 party/interests——
        // 此前仅有 party 时整个 sync 被过滤为 null（同行人单独回写场景标签不同步）
        ChatServiceImpl.PreferenceSync preferenceSync = null;
        if (routedItineraryId != null) {
            // HF-1（2026-11-17 用户实报"本轮偏好标签偶发不实时更新"）：生产 mode=rabbit 下
            // 行程行由 MQ 消费者异步落库，done 帧此处 briefOf（selectById）存在毫秒级竞态——
            // 行未可见→orElse(null)→preferenceSync 缺失（重登后行已在=回填正确，与本症状吻合）。
            // 修复=有界重试（首试即时；空则 200ms×4 至多 800ms，仅竞态窗才付出延迟）。
            java.util.Optional<ChatServiceImpl.PreferenceSync> syncOpt = java.util.Optional.empty();
            for (int attempt = 1; attempt <= 5; attempt++) {
                var briefOpt = itineraryBriefPort.briefOf(userId, routedItineraryId);
                if (briefOpt.isPresent()) {
                    syncOpt = briefOpt
                            .map(b -> new ChatServiceImpl.PreferenceSync(
                                    b.destination(), b.days(), b.budget(), b.party(),
                                    b.interests() == null || b.interests().isEmpty()
                                            ? null : b.interests(),
                                    b.startDate()))
                            .filter(ps -> ps.destination() != null || ps.days() != null
                                    || ps.budget() != null || ps.startDate() != null
                                    || ps.party() != null
                                    || (ps.interests() != null && !ps.interests().isEmpty()));
                    if (attempt > 1) {
                        log.info("[ChatPreference] briefOf 竞态重试命中: itineraryId={}, attempts={}",
                                routedItineraryId, attempt);
                    }
                    break;
                }
                if (attempt < 5) {
                    try {
                        Thread.sleep(200);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
            preferenceSync = syncOpt.orElse(null);
        }
        return preferenceSync;
    }

    /** CV 审计（R-4 余面）：尾段提取——done 帧业务载荷组装（原 627-686 行区间纯提取；键序不变）。 */
    private java.util.Map<String, Object> assembleDoneExtras(
            ChatServiceImpl.PreferenceConflict preferenceConflict, ChatServiceImpl.PreferenceSync preferenceSync,
            Long routedItineraryId, String response, ChatRoutingStep.StreamRouteResult routed) {
        // 兼容死代码（恒 null，原实现同形）：询问卡载荷保留
        ChatServiceImpl.AnchorSuggestion suggestion = null;
        // BW-13：doneExtras 组装（M25/M26/M28 条件逻辑自框架 ChatStreamServiceImpl 逐行搬迁；
        // 键序=原 done 帧业务键序：preferenceConflict?→preferenceSync?→suggestion?）
        java.util.Map<String, Object> doneExtras = new java.util.LinkedHashMap<>();
        // M25（E4 收尾）：目的地冲突信号（null 不追加=旧契约字节不变）
        if (preferenceConflict != null) {
            doneExtras.put("preferenceConflict", java.util.Map.of(
                    "preferredDestination", preferenceConflict.preferredDestination(),
                    "anchoredDestination", preferenceConflict.anchoredDestination(),
                    "source", preferenceConflict.source() == null
                            ? "anchor" : preferenceConflict.source()));
        }
        // M26-F3：本轮有效约束回写（null 不追加；前端同步偏好标签）
        if (preferenceSync != null) {
            java.util.Map<String, Object> sync = new java.util.LinkedHashMap<>();
            if (preferenceSync.destination() != null) {
                sync.put("destination", preferenceSync.destination());
            }
            if (preferenceSync.days() != null) {
                sync.put("days", preferenceSync.days());
            }
            if (preferenceSync.budget() != null) {
                sync.put("budget", preferenceSync.budget());
            }
            if (preferenceSync.party() != null) {
                sync.put("party", preferenceSync.party());
            }
            // M28-3：出发日期（yyyy-MM-dd；routePlan 首日提取，前端同步"出发日期"标签）
            if (preferenceSync.startDate() != null) {
                sync.put("startDate", preferenceSync.startDate());
            }
            if (preferenceSync.interests() != null && !preferenceSync.interests().isEmpty()) {
                sync.put("interests", preferenceSync.interests());
            }
            if (!sync.isEmpty()) {
                doneExtras.put("preferenceSync", sync);
            }
        }
        // M23（P-D）：锚定询问载荷（null 不追加=旧契约字节不变；parity 兼容）
        if (suggestion != null) {
            doneExtras.put("suggestion", java.util.Map.of(
                    "type", suggestion.type(),
                    "itineraryId", suggestion.itineraryId(),
                    "title", suggestion.title() == null ? "" : suggestion.title()));
        }
        // T-2：JSON 响应 itineraryId 填充（CK-C5：框架字段退役→doneExtras 承载；
        // 非规划/replay 轮 null 不放键；不入 done 帧=SSE 金样字节不变）
        if (routedItineraryId != null) {
            doneExtras.put("itineraryId", routedItineraryId);
        }
        // CR-A4：done 帧 finalContent——图流/直答两分支标注后终稿（前端 A3 消费：
        // token 流=裸文本，grounding/链接标注只落库；键缺失=前端回退 streamed 文本；
        // 阻塞分支不发=分块流已是终稿；协议只增不改=doneExtras verbatim 透传）
        if (response != null && !response.isBlank()) {
            doneExtras.put("finalContent", response);
        }
        // CS-C2：done 帧增量字段 fallbackReason（兜底归因透出；修订⑫d 通道预留超集=
        // 未发射值永不渲染；doneExtras verbatim 透传=零框架改动）
        if (routed.fallback() && routed.fallbackReason() != null) {
            doneExtras.put("fallbackReason", routed.fallbackReason());
        }
        return doneExtras;
    }

    /** M25（E4 收尾）：偏好目的地 vs 锚定目的地冲突（确定性；无冲突/无偏好 → null）。 */
    private ChatServiceImpl.PreferenceConflict preferenceConflictOf(
            com.travel.common.dto.PreferenceTagsDTO preferences, String anchorSection) {
        if (preferences == null || preferences.getDestination() == null || preferences.getDestination().isBlank()) {
            return null;
        }
        String anchored = anchorBriefsDestination(anchorSection);
        if (anchored == null || anchored.equals(preferences.getDestination())) {
            return null;
        }
        return new ChatServiceImpl.PreferenceConflict(
                preferences.getDestination(), anchored, "anchor");
    }

    /**
     * M28-4：无锚定会话的回退冲突比对——偏好目的地 vs 会话最新行程目的地。
     * 降级语义：任一失败返回 null（可见性信号不阻断主链路）。source=itinerary。
     */
    private ChatServiceImpl.PreferenceConflict
    conflictAgainstSessionItinerary(Long userId, String sessionId, String preferred) {
        try {
            java.util.List<Long> ids = itineraryBriefPort.findSessionItineraryIds(sessionId);
            if (ids.isEmpty()) {
                return null;
            }
            return itineraryBriefPort.briefOf(userId, ids.get(0))
                    .map(b -> b.destination())
                    .filter(d -> d != null && !d.isBlank() && !d.equals(preferred))
                    .map(d -> new ChatServiceImpl.PreferenceConflict(preferred, d, "itinerary"))
                    .orElse(null);
        } catch (Exception e) {
            log.debug("[ChatService] 会话行程目的地回退比对降级: {}", e.getMessage());
            return null;
        }
    }

    /** M23b（E4）：从【锚定行程】段提取首个锚定目的地（单锚定首发；无则 null）。 */
    private String anchorBriefsDestination(String anchorSection) {
        if (anchorSection == null) {
            return null;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("目的地:([^\s]+)").matcher(anchorSection);
        return m.find() ? m.group(1) : null;
    }

    /**
     * M28-5：会话"首个行程"判定（自动锚定资格）。
     *
     * <p>M28-4 首版要求 findSessionItineraryIds 为空——但结果装配在路由回写之后执行，
     * 本轮新建的行程已挂到会话上（列表恒非空），条件永假（M23 询问卡同病从未真正触发）。
     * 修正语义：会话无任何行程，或唯一行程恰为本轮新建/改写的那个。</p>
     */
    static boolean isSessionFirstItinerary(Long routedItineraryId, java.util.List<Long> sessionItineraries) {
        if (routedItineraryId == null) {
            return false;
        }
        return sessionItineraries == null || sessionItineraries.isEmpty()
                || (sessionItineraries.size() == 1 && sessionItineraries.contains(routedItineraryId));
    }

    /**
     * M28-2：偏好-锚定冲突的回答口径说明指令（确定性文本，追加在 composed 末尾）。
     *
     * <p>要求模型在回答开头用一两句话向用户说明：锚定行程目的地与偏好目的地不一致、
     * 本轮按偏好目的地处理（受限原因与依据可见），并指引用户可通过输入框下方的
     * 冲突卡片选择「保留锚定」回到锚定行程。静态纯函数便于单测。</p>
     *
     * <p>BV-2（R19 定版=结构化模板占位符）：preferred（用户偏好 LLM 抽取串）与
     * anchored（正则取自 anchorSection）均为用户可控文本——消毒（控制字符剥离
     * +50 字截断）后嵌入固定格式模板，禁裸拼；消毒后值无法拆模板结构/伪造段边界。</p>
     */
    static String conflictAnswerGuidance(String preferred, String anchored) {
        String pref = ChatService.sanitizeEmbedded(preferred, 50);
        String anch = ChatService.sanitizeEmbedded(anchored, 50);
        return "【本轮口径说明（回答要求）】检测到用户当前锚定行程的目的地为「" + anch
                + "」，与用户偏好目的地「" + pref + "」不一致。本轮行程已按偏好目的地「"
                + pref + "」处理。请在回答的最开头先用一小段自然的话向用户说明这一点"
                + "（指出锚定行程与偏好目的地不一致、本轮按偏好目的地规划，属于系统按用户最新偏好执行的口径），"
                + "并提示用户：若想继续按锚定行程（" + anch + "）调整，可点击输入框下方提示条中的「保留锚定」。"
                + "说明须简短（两三句内），之后再进入正题。";
    }

    /** CV-H7b：相位提取——准备段（原 runStreamInternal 212-241 行区间纯提取；行为等价：
     *  anchorIds 快照/轮次门领号/取消令牌注册/幂等行绑定/外部取消检查接线）。 */
    private TurnPreparation extractPreparation(
            ChatStreamExecutor.ChatStreamPrepared prepared, ChatProgressListener listener) {
        // M23（E1）：消息内锚定快照（per-turn truth；切换/勾选随消息生效）
        java.util.List<Long> anchorIds = prepared.anchorIds() == null
                ? java.util.List.of() : prepared.anchorIds();
        ChatServiceImpl.PreferenceConflict preferenceConflict = null;
        String sessionId = prepared.sessionId();
        String message = prepared.message();
        Long userId = prepared.userId();
        String clientMessageId = prepared.clientMessageId();
        ChatProgressListener l = listener == null ? ChatProgressListener.NOOP : listener;
        // CS-A1b（E-189）：轮次门领号——跨实例位移仲裁（新轮 INR 覆盖式递增；-1=fail-open 跳过）
        // CV-A4（E-188）：先领号再注册——令牌身份=本轮 epoch（-1/0=通配 fail-open 旧语义）
        long turnEpoch = turnGateStore != null ? turnGateStore.claimEpoch(sessionId) : -1L;
        // M6-40：在途轮次登记取消令牌（finally 移除）
        TurnCancellation cancellation = cancellationRegistry.register(clientMessageId, turnEpoch);
        if (cancellation == null) {
            cancellation = TurnCancellation.NOOP;
        }
        // CV-A4（E-188）：注册后绑定尝试身份到幂等行（行不在 PENDING/已被更大 epoch 绑定=false，无害）
        if (turnEpoch > 0) {
            chatPersistenceStep.bindAttempt(sessionId, clientMessageId, turnEpoch);
        }
        CancellationState turnState = CancellationState.RUNNING;
        // M6-44：Redis 中断标记作为跨实例权威兜底 + CS-A1b 位移复合 + CV-A4 身份化
        cancellation.attachExternalCancelCheck(
                () -> breakpointStore.isInterrupted(clientMessageId, turnEpoch)
                        || (turnEpoch > 0 && turnGateStore.isDisplaced(sessionId, turnEpoch)));
        return new TurnPreparation(anchorIds, preferenceConflict, sessionId, message,
                userId, clientMessageId, l, turnEpoch, cancellation, turnState);
    }

    /** 准备段载荷 record（相位提取面）。 */
    private record TurnPreparation(
            java.util.List<Long> anchorIds,
            ChatServiceImpl.PreferenceConflict preferenceConflict,
            String sessionId,
            String message,
            Long userId,
            String clientMessageId,
            ChatProgressListener listener,
            long turnEpoch,
            TurnCancellation cancellation,
            CancellationState turnState) {
    }

    /** CV-H7b：相位提取——异常分类面（原 runStreamInternal 739-763 行区间纯提取；
     *  限流/额度不足两特例分支在此直接抛出，其余落 FAILED 后返回，由调用方原样 {@code throw e}
     *  （precise rethrow 面由调用方的 catch 承载）；中断面〔isInterruptedCause→TurnInterruptedException〕
     *  留守 catch 首段不迁移）。
     *  CV 审计（R-4 余面③）：首版恒返回 null，调用方的 {@code if (classified != null)} 为恒假分支——
     *  返回类型收敛为 void、恒假分支删除。 */
    private void classifyStreamFailure(Exception e, String sessionId,
            String clientMessageId, long turnEpoch,
            ChatStreamExecutor.ChatStreamPrepared prepared) {
        if (ModelQuotaExceptionSupport.isRateLimited(e)) {
            log.warn("[ChatStream] 模型限流(429→40301): sessionId={}, key={}, model={}",
                    sessionId, clientMessageId, prepared.model());
            chatPersistenceStep.failTurn(clientMessageId, turnEpoch > 0 ? Long.valueOf(turnEpoch) : null);
            throw new BusinessException(ErrorCode.RATE_LIMITED.code(),
                    ErrorCode.RATE_LIMITED.message(), e);
        }
        // M8-9h/M8-9i/M8-9m：模型额度不足（如 DashScope 403 Free quota
        // exhausted）——统一转为明确业务码 40303，SSE/JSON 前端可展示“模型额度
        // 不足”提示而非原始 403；覆盖三种形态：原始 403（cause 链）、
        // ChatRoutingStep 包装的 40303、QuotaShortCircuitInterceptor 短路抛出的
        // 无 cause 40303。BU-1 后语义恢复准确（三分后 40303=真额度不足）。
        if (ChatServiceImpl.isQuotaFailure(e)) {
            log.warn("[ChatStream] 模型额度不足: sessionId={}, key={}", sessionId, clientMessageId);
            chatPersistenceStep.failTurn(clientMessageId, turnEpoch > 0 ? Long.valueOf(turnEpoch) : null);
            throw new BusinessException(ErrorCode.MODEL_QUOTA_EXCEEDED.code(),
                    ChatServiceImpl.buildModelQuotaMessage(prepared.model()), e);
        }
        // M4-3（复核观察项 2）：步骤 3~9 意外异常时幂等记录置 FAILED——
        // 否则 PENDING 悬挂，同键重试永远 40904（failTurn 对空键/开关关为 no-op）
        // M7-8：必须打 ERROR——ChatStreamService 会把该异常转成 SSE error 事件
        // 且不打日志，若此处静默则“组装完成但无路由/落库”的故障无法排查
        log.error("[ChatStream] 执行异常: sessionId={}, key={}", sessionId, clientMessageId, e);
        chatPersistenceStep.failTurn(clientMessageId, turnEpoch > 0 ? Long.valueOf(turnEpoch) : null);
    }
}