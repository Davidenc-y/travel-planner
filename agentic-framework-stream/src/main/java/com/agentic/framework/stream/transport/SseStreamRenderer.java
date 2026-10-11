package com.agentic.framework.stream.transport;

import reactor.core.publisher.Flux;

import com.agentic.framework.stream.core.StreamEvent;
import com.agentic.framework.stream.service.SseStreamAdapter;

/**
 * BJ-5：SSE 渲染器——委托既有 SseStreamAdapter（行为逐字节等价，P0-⑬ SSE 零触碰的等价面）。
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public class SseStreamRenderer implements StreamResponseRenderer {

    private final SseStreamAdapter adapter;

    public SseStreamRenderer(SseStreamAdapter adapter) {
        this.adapter = adapter;
    }

    @Override
    public Object render(Flux<StreamEvent> events, RenderOptions options) {
        return adapter.toEmitter(events, options.timeoutMs(), options.keepaliveMs());
    }
}
