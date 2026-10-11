package com.agentic.framework.stream.transport;

import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import reactor.core.publisher.Flux;

import com.agentic.framework.stream.core.StreamEvent;
import com.agentic.framework.stream.core.StreamEventType;

/**
 * BJ-5：轮次聚合纯函数（token→全文拼接、done 载荷透传、error 首错短路并截断收集）。
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public final class StreamTurnAggregator {

    /** 聚合结果：content=token 全文；donePayload=done 事件 data（可 null）；firstError=首个 ERROR 事件（可 null）。 */
    public record TurnAggregate(String content, Map<String, Object> donePayload, StreamEvent firstError) {
    }

    private StreamTurnAggregator() {
    }

    public static TurnAggregate aggregate(Flux<StreamEvent> events) {
        StringBuilder content = new StringBuilder();
        AtomicReference<Map<String, Object>> done = new AtomicReference<>();
        AtomicReference<StreamEvent> error = new AtomicReference<>();
        events.takeUntil(e -> e.type() == StreamEventType.ERROR)
                .doOnNext(e -> {
                    switch (e.type()) {
                        case TOKEN -> content.append(textOf(e));
                        case DONE -> done.set(castDone(e));
                        case ERROR -> error.set(e);
                        default -> {
                        }
                    }
                })
                .blockLast();
        return new TurnAggregate(content.toString(), done.get(), error.get());
    }

    /** done 工厂契约（done(meta, Map)）保证 data 为 Map 形态 */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> castDone(StreamEvent e) {
        return e.data() instanceof Map<?, ?> data ? (Map<String, Object>) data : null;
    }

    private static String textOf(StreamEvent e) {
        if (e.data() instanceof Map<?, ?> data && data.get("text") instanceof String text) {
            return text;
        }
        return "";
    }
}
