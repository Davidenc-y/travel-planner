package com.agentic.framework.stream.service.executor;

import com.agentic.framework.stream.cancellation.registry.TurnCancellationRegistry;
import com.agentic.framework.stream.cancellation.TurnInterruptedException;

import com.agentic.framework.core.exception.AgenticCodedException;
import com.agentic.framework.stream.core.AbstractStreamingPipeline;
import com.agentic.framework.stream.core.StreamEvent;
import com.agentic.framework.stream.core.StreamMeta;
import com.agentic.framework.stream.core.StreamMetrics;
import com.agentic.framework.stream.core.StreamPreflight;
import com.agentic.framework.stream.core.StreamRequest;
import com.agentic.framework.stream.core.StreamingChunker;
import com.agentic.framework.stream.config.AgenticStreamProperties;
import com.agentic.framework.stream.service.StreamErrorMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * M6：聊天域流式 Pipeline（中立模块，不依赖宿主规划模块）。
 *
 * <p>AD-2a 接口化：原类改名 Impl（方法体零变更），@Component 在 Impl；
 * 公共契约为 {@link ChatStreamService} 接口。通过 {@link ChatStreamExecutor} 端口复用
 * 九步流水线与幂等语义；思考阶段经 listener 输出，最终回答经 {@link StreamingChunker}
 * 分块输出；A-P2 支持 COMPLETED 重放的 Last-Event-ID 确定性续传。</p>
 */
@Slf4j
public class ChatStreamServiceImpl extends AbstractStreamingPipeline implements ChatStreamService {

    private final ChatStreamExecutor executor;
    private final AgenticStreamProperties props;
    // M6-40：SSE/WebFlux 断开即取消在途轮次（响应式 dispose + 标记）
    private final TurnCancellationRegistry cancellationRegistry;

    public ChatStreamServiceImpl(ChatStreamExecutor executor, AgenticStreamProperties props,
                                 StreamMetrics metrics,
                                 TurnCancellationRegistry cancellationRegistry) {
        super(metrics);
        this.executor = executor;
        this.props = props;
        this.cancellationRegistry = cancellationRegistry;
    }

    @Override
    public StreamPreflight preflight(StreamRequest request) {
        try {
            ChatStreamExecutor.ChatStreamPrepared prepared = executor.prepareStream(
                    request.userId(), request.sessionId(), request.input(),
                    request.clientMessageId(), modelOf(request),
                    ChatTransportAttrs.anchorIds(request.attributes()),
                    ChatTransportAttrs.preferences(request.attributes()));
            return StreamPreflight.ok(prepared);
        } catch (RuntimeException e) {
            // BR-1（R1 修正形态）：编码异常面经 instanceof 分流（纯接口不可直接 catch
            // 也不可 extends Throwable——编译双实锚）；code/message 提取面与原
            // catch(BusinessException) 分支逐点等价（coded 不进 log.error）
            if (e instanceof AgenticCodedException ce) {
                return StreamPreflight.fail(ce.getCode(), e.getMessage());
            }
            log.error("[ChatStream] preflight 意外异常: sessionId={}", request.sessionId(), e);
            return StreamPreflight.fail(50000, "流式处理失败，请稍后重试");
        }
    }

    /** M23b（E4）：偏好/锚定读取契约单点=ChatTransportAttrs（BP-4：裸键重复实现与
     * BP-4：裸键重复实现与自建 ObjectMapper 消除——E-86 回潮清除，Jackson 归一语义经其 MAPPER 单例等价保留）。
     * M7 Batch 2：从 StreamRequest.attributes 读取请求级 model（无则 null）。 */
    private static String modelOf(StreamRequest request) {
        Object model = request.attributes().get("model");
        return model instanceof String s && !s.isBlank() ? s : null;
    }

    @Override
    protected Flux<StreamEvent> doStream(StreamRequest request, StreamPreflight preflight) {
        if (!(preflight.context() instanceof ChatStreamExecutor.ChatStreamPrepared prepared)) {
            throw new IllegalStateException("chat 流式门禁产物类型缺失: "
                    + (preflight.context() == null ? "null" : preflight.context().getClass()));
        }
        StreamMeta meta = new StreamMeta(newRequestId(), request.sessionId(),
                request.clientMessageId(), request.domain(), null, prepared.replay());
        if (prepared.replay()) {
            String replay = prepared.gate().replayResponse();
            int tokens = prepared.gate().replayTokens() == null
                    ? 0 : prepared.gate().replayTokens();
            // A-P2：确定性分块 + Last-Event-ID 续传（分块下标即事件 id，无需落库）
            List<String> chunks = StreamingChunker.chunk(replay, props.getChunkMaxChars());
            int doneId = chunks.size() + 1;
            int from = replayFrom(request.lastEventId(), doneId);
            return Flux.range(from, chunks.size() - from)
                    .map(i -> StreamEvent.token(meta, chunks.get(i), String.valueOf(i + 1)))
                    .concatWith(Flux.just(StreamEvent.done(meta, Map.of(
                            "sessionId", request.sessionId(),
                            "tokens", tokens,
                            "replayed", true), String.valueOf(doneId))));
        }
        // M6-10 修正：token 事件 id = 分块序号（1-based），done id = 序号+1；
        // thinking/ping 不带 id，保证普通流与重放流 id 语义一致（断线续传可映射）
        AtomicInteger tokenSeq = new AtomicInteger(0);
        return Flux.<StreamEvent>create(sink -> {
            // M6-40：客户端断开（abort/切会话/关页）→ 取消在途轮次
            // CV-A5（E-188）：优先消费控制器铸造的 turnAttemptRef（网关 DELETE 按同 ref
            // 定向取消）；缺省自铸。禁按 cmid 裸寻址的新增取消入口
            Object attrRef = request.attributes() == null
                    ? null : request.attributes().get("turnAttemptRef");
            final String attemptRef = (attrRef instanceof String r && !r.isBlank())
                    ? cancellationRegistry.reserveRef(request.clientMessageId(), r)
                    : cancellationRegistry.reserve(request.clientMessageId());
            sink.onCancel(() -> cancellationRegistry.cancelByRef(attemptRef));
            // 2026-12-07 实弹修正：直播分块与重放分块同边界（原先按每个模型增量各自分块，首轮流 10+ 个事件而
            // 重放只有 4 个——客户端拿直播事件 id 续读时切点对不上）。累积文本能切出下一块时才发射当前块。
            final AlignedLiveChunker liveChunks = new AlignedLiveChunker(props.getChunkMaxChars(),
                    chunk -> sink.next(StreamEvent.token(meta, chunk, String.valueOf(tokenSeq.incrementAndGet()))));
            try {
                ChatStreamExecutor.ChatStreamResult result = executor.runStream(prepared,
                        new ChatProgressListener() {
                            @Override
                            public void onThinking(String stage, String message) {
                                sink.next(StreamEvent.thinking(meta, stage, message));
                            }

                            @Override
                            public void onToken(String text) {
                                liveChunks.accept(text);
                            }

                            @Override
                            public void onResponse(String response) {
                                liveChunks.accept(response);
                            }
                        });
                liveChunks.flushTail();
                Map<String, Object> done = new LinkedHashMap<>();
                done.put("sessionId", request.sessionId());
                done.put("messageId", result.assistantMessageId());
                done.put("tokens", result.aiTokens());
                if (result.sessionTitle() != null) {
                    done.put("sessionTitle", result.sessionTitle());
                }
                // BW-13：doneExtras 按迭代序 verbatim 插入（业务键在 replayed 之前——
                // M25/M26/M28 条件组装逻辑已迁业务侧 ChatServiceImpl）
                if (result.doneExtras() != null) {
                    done.putAll(result.doneExtras());
                }
                done.put("replayed", false);
                sink.next(StreamEvent.done(meta, done,
                        String.valueOf(tokenSeq.get() + 1)));
                sink.complete();
            } catch (Exception e) {
                // M8-9h：编码异常（BR-1 接口形态——业务 BusinessException 为现有实现，
                // 如模型额度不足 40303）透传业务码与友好文案，
                // 前端据此展示“模型额度不足”明确提示；其余异常仍按 50000 原始信息
                if (e instanceof AgenticCodedException ce) {
                    sink.next(StreamEvent.error(meta, ce.getCode(), e.getMessage()));
                } else if (e instanceof TurnInterruptedException) {
                    // AA-1a/AR-2：控制流中断=预期事件（40906），与 GlobalExceptionHandler
                    // 标记分支同口径——SSE 内部路径不经全局处理器，须独立收敛
                    sink.next(StreamEvent.error(meta, 40906, "轮次已中断"));
                } else {
                    // BW-13：非编码异常=稳定通用文案（详情降 log——原 e.getMessage() 直送
                    // 可能泄露内部信息且文案不稳定）
                    log.warn("[ChatStream] 流式处理失败: {}", e.getMessage(), e);
                    sink.next(StreamEvent.error(meta, 50000, "流式处理失败，请稍后重试"));
                }
                sink.complete();
            }
        }, reactor.core.publisher.FluxSink.OverflowStrategy.BUFFER)
                .subscribeOn(Schedulers.boundedElastic());
    }

    /**
     * 2026-12-07 实弹修正：直播分块与重放分块同边界。贪心分块器（句子结束符优先、定长兜底）从左到右切分，
     * 一块的边界只取决于它前面的文本——所以"累积文本已经能切出下一块"时，当前块的边界就已经确定；
     * 此刻发射它与对最终全文做一次分块得到的同一块逐字相等。最后一块在收尾时发射。
     */
    static final class AlignedLiveChunker {
        private final StringBuilder buf = new StringBuilder();
        private final int maxChars;
        private final java.util.function.Consumer<String> emit;
        /** 已发射的字符数 = 最后一个已发射块的结束下标 = 下一个待发射块的起始下标。 */
        private int emitted;

        AlignedLiveChunker(int maxChars, java.util.function.Consumer<String> emit) {
            this.maxChars = maxChars;
            this.emit = emit;
        }

        void accept(String delta) {
            if (delta == null || delta.isEmpty()) {
                return;
            }
            buf.append(delta);
            List<String> chunks = StreamingChunker.chunk(buf.toString(), maxChars);
            int offset = 0;
            for (int i = 0; i < chunks.size() - 1; i++) {   // 最后一块仍可能增长，先不发射
                if (offset >= emitted) {
                    emit.accept(chunks.get(i));
                    emitted = offset + chunks.get(i).length();
                }
                offset += chunks.get(i).length();
            }
        }

        void flushTail() {
            if (buf.length() > emitted) {
                emit.accept(buf.substring(emitted));
                emitted = buf.length();
            }
        }
    }

    /**
     * A-P2：把 Last-Event-ID（1-based 事件 id）映射为 0-based 起始下标。
     *
     * <p>标准 SSE 语义：Last-Event-ID=N 表示客户端已收到 id=N 的事件，
     * 服务端从 id=N+1 开始续传；即起始下标 = N（0-based），避免重复发送最后一块。</p>
     */
    private static int replayFrom(String lastEventId, int doneId) {
        if (lastEventId == null || lastEventId.isBlank()) {
            return 0;
        }
        try {
            int id = Integer.parseInt(lastEventId.trim());
            if (id <= 0) {
                return 0;
            }
            return Math.min(id, doneId - 1);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
