package com.agentic.framework.stream.service.executor;

import com.agentic.framework.stream.service.cancellation.TurnCancellationRegistry;
import com.agentic.framework.stream.service.cancellation.TurnInterruptedException;

import com.travel.common.exception.BusinessException;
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
 * M6：聊天域流式 Pipeline（中立模块，不依赖 travel-planning）。
 *
 * <p>AD-2a 接口化：原类改名 Impl（方法体零变更），@Component 在 Impl；
 * 公共契约为 {@link ChatStreamService} 接口。通过 {@link ChatStreamExecutor} 端口复用
 * 九步流水线与幂等语义；思考阶段经 listener 输出，最终回答经 {@link StreamingChunker}
 * 分块输出；A-P2 支持 COMPLETED 重放的 Last-Event-ID 确定性续传。</p>
 */
@Slf4j
@Component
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
                    request.clientMessageId(), modelOf(request), anchorIdsOf(request),
                    preferencesOf(request));
            return StreamPreflight.ok(prepared);
        } catch (BusinessException e) {
            return StreamPreflight.fail(e.getCode(), e.getMessage());
        } catch (RuntimeException e) {
            log.error("[ChatStream] preflight 意外异常: sessionId={}", request.sessionId(), e);
            return StreamPreflight.fail(50000, "流式处理失败，请稍后重试");
        }
    }

    /** M23b（E4）：从 StreamRequest.attributes 读取偏好标签（DTO 直传或 Map→DTO， Jackson 容错）。 */
    @SuppressWarnings("unchecked")
    private static com.travel.common.dto.PreferenceTagsDTO preferencesOf(StreamRequest request) {
        Object prefs = request.attributes().get("preferences");
        // M28-12：控制器直传 body 反序列化产物（PreferenceTagsDTO）——此前两端流式
        // 控制器均只放 model，preferences/anchorIds 无生产方，面板设置静默失效
        if (prefs instanceof com.travel.common.dto.PreferenceTagsDTO dto) {
            return dto;
        }
        if (prefs instanceof Map<?, ?> map) {
            try {
                return new com.fasterxml.jackson.databind.ObjectMapper()
                        .convertValue(map, com.travel.common.dto.PreferenceTagsDTO.class);
            } catch (Exception e) {
                return null;
            }
        }
        return null;
    }

    /** M23（E1）：从 StreamRequest.attributes 读取消息内锚定快照（per-turn truth）。 */
    private static java.util.List<Long> anchorIdsOf(StreamRequest request) {
        Object ids = request.attributes().get("anchorIds");
        if (ids instanceof java.util.List<?> list) {
            return list.stream()
                    .filter(x -> x instanceof Number)
                    .map(x -> ((Number) x).longValue())
                    .toList();
        }
        return java.util.List.of();
    }

    /** M7 Batch 2：从 StreamRequest.attributes 读取请求级 model（无则 null）。 */
    private static String modelOf(StreamRequest request) {
        Object model = request.attributes().get("model");
        return model instanceof String s && !s.isBlank() ? s : null;
    }

    @Override
    protected Flux<StreamEvent> doStream(StreamRequest request, StreamPreflight preflight) {
        ChatStreamExecutor.ChatStreamPrepared prepared =
                (ChatStreamExecutor.ChatStreamPrepared) preflight.context();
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
            sink.onCancel(() -> cancellationRegistry.cancel(request.clientMessageId()));
            try {
                ChatStreamExecutor.ChatStreamResult result = executor.runStream(prepared,
                        new ChatProgressListener() {
                            @Override
                            public void onThinking(String stage, String message) {
                                sink.next(StreamEvent.thinking(meta, stage, message));
                            }

                            @Override
                            public void onToken(String text) {
                                if (text == null || text.isEmpty()) {
                                    return;
                                }
                                for (String chunk : StreamingChunker.chunk(
                                        text, props.getChunkMaxChars())) {
                                    sink.next(StreamEvent.token(meta, chunk,
                                            String.valueOf(tokenSeq.incrementAndGet())));
                                }
                            }

                            @Override
                            public void onResponse(String response) {
                                for (String chunk : StreamingChunker.chunk(
                                        response, props.getChunkMaxChars())) {
                                    sink.next(StreamEvent.token(meta, chunk,
                                            String.valueOf(tokenSeq.incrementAndGet())));
                                }
                            }
                        });
                Map<String, Object> done = new LinkedHashMap<>();
                done.put("sessionId", request.sessionId());
                done.put("messageId", result.assistantMessageId());
                done.put("tokens", result.aiTokens());
                if (result.sessionTitle() != null) {
                    done.put("sessionTitle", result.sessionTitle());
                }

                // M25（E4 收尾）：目的地冲突信号（null 不追加=旧契约字节不变）
                if (result.preferenceConflict() != null) {
                    done.put("preferenceConflict", Map.of(
                            "preferredDestination", result.preferenceConflict().preferredDestination(),
                            "anchoredDestination", result.preferenceConflict().anchoredDestination(),
                            "source", result.preferenceConflict().source() == null
                                    ? "anchor" : result.preferenceConflict().source()));
                }
                // M26-F3：本轮有效约束回写（null 不追加；前端同步偏好标签）
                if (result.preferenceSync() != null) {
                    java.util.Map<String, Object> sync = new LinkedHashMap<>();
                    if (result.preferenceSync().destination() != null) {
                        sync.put("destination", result.preferenceSync().destination());
                    }
                    if (result.preferenceSync().days() != null) {
                        sync.put("days", result.preferenceSync().days());
                    }
                    if (result.preferenceSync().budget() != null) {
                        sync.put("budget", result.preferenceSync().budget());
                    }
                    if (result.preferenceSync().party() != null) {
                        sync.put("party", result.preferenceSync().party());
                    }
                    // M28-3：出发日期（yyyy-MM-dd；routePlan 首日提取，前端同步"出发日期"标签）
                    if (result.preferenceSync().startDate() != null) {
                        sync.put("startDate", result.preferenceSync().startDate());
                    }
                    if (result.preferenceSync().interests() != null
                            && !result.preferenceSync().interests().isEmpty()) {
                        sync.put("interests", result.preferenceSync().interests());
                    }
                    if (!sync.isEmpty()) {
                        done.put("preferenceSync", sync);
                    }
                }
                // M23（P-D）：锚定询问载荷（null 不追加=旧契约字节不变；parity 兼容）
                if (result.suggestion() != null) {
                    done.put("suggestion", Map.of(
                            "type", result.suggestion().type(),
                            "itineraryId", result.suggestion().itineraryId(),
                            "title", result.suggestion().title() == null ? "" : result.suggestion().title()));
                }
                done.put("replayed", false);
                sink.next(StreamEvent.done(meta, done,
                        String.valueOf(tokenSeq.get() + 1)));
                sink.complete();
            } catch (Exception e) {
                // M8-9h：业务异常（如模型额度不足 40303）透传业务码与友好文案，
                // 前端据此展示“模型额度不足”明确提示；其余异常仍按 50000 原始信息
                if (e instanceof BusinessException be) {
                    sink.next(StreamEvent.error(meta, be.getCode(), be.getMessage()));
                } else if (e instanceof TurnInterruptedException) {
                    // AA-1a/AR-2：控制流中断=预期事件（40906），与 GlobalExceptionHandler
                    // 标记分支同口径——SSE 内部路径不经全局处理器，须独立收敛
                    sink.next(StreamEvent.error(meta, 40906, "轮次已中断"));
                } else {
                    sink.next(StreamEvent.error(meta, 50000,
                            e.getMessage() == null ? "流式处理失败" : e.getMessage()));
                }
                sink.complete();
            }
        }, reactor.core.publisher.FluxSink.OverflowStrategy.BUFFER)
                .subscribeOn(Schedulers.boundedElastic());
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
