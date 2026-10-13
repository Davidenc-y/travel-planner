package com.agentic.framework.stream.transport;

import java.util.LinkedHashMap;
import java.util.Map;

import reactor.core.publisher.Flux;

import com.agentic.framework.stream.core.StreamEvent;

/**
 * BJ-5：JSON 渲染器——Flux 聚合（token 拼接全文 + done 载荷透传 + error 首错短路）。
 * 聚合逻辑全部委托 {@link StreamTurnAggregator} 纯函数；本类只做形态映射。
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public class JsonStreamRenderer implements StreamResponseRenderer {

    /** R16 预留内容键（BJ-6 控制器组装 {"code":0,"data":{...,"content":...}} 时消费）。 */
    public static final String CONTENT_KEY = "content";

    @Override
    public Map<String, Object> render(Flux<StreamEvent> events, RenderOptions options) {
        StreamTurnAggregator.TurnAggregate agg = StreamTurnAggregator.aggregate(events);
        if (agg.firstError() != null) {
            Map<String, Object> error = new LinkedHashMap<>();
            error.put("error", true);
            error.put("message", agg.firstError().message() == null ? "" : agg.firstError().message());
            Map<String, Object> dm = agg.firstError().dataAsMap();
            if (dm != null && dm.get("code") instanceof Number code) {
                error.put("code", code.intValue());
            }
            return error;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        if (agg.donePayload() != null) {
            body.putAll(agg.donePayload());
        }
        body.put(CONTENT_KEY, agg.content());
        return body;
    }
}
