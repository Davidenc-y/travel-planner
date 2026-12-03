package com.travel.planning.controller;

import com.travel.common.exception.BusinessException;
import com.travel.common.exception.ErrorCode;
import com.travel.common.result.R;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * CV-H8a 切片 4（op 5）：客户端降级事件上报端点（内存计数面）。
 *
 * <p>语义：POST /api/v1/client-events，请求体 {@code {type, detail?}}；type 非空且匹配
 * {@code [a-z0-9_-]{1,64}}、detail 长度 ≤256，否则参数码（40001）。
 * {@link ObjectProvider MeterRegistry} 存在时计数 {@code travel.client.degraded.total{type}}，
 * 缺位=空操作。<b>不落库、不记录 detail 正文</b>（只 log.debug type）。
 * JWT=WebConfig {@code /api/**} 拦截器默认覆盖（不加 exclude），限流同覆盖。
 * （02 方案明确授权新增端点——P0 ⑨ 不计。）</p>
 */
@Slf4j
@RestController
public class ClientEventController {

    /** type 合法形态（英文 snake_case 上报面，1~64 字符） */
    private static final Pattern TYPE_PATTERN = Pattern.compile("[a-z0-9_-]{1,64}");

    /** CW-S2：允许直接落盘为指标 tag 的已知客户端事件白名单（其余归 other，防高基数打爆 MeterRegistry）。 */
    static final java.util.Set<String> KNOWN_TYPES = java.util.Set.of(
            "stream-to-json", "stream_to_json_fallback", "degraded", "interrupted",
            "sse_error", "sse_timeout", "sse_reconnect", "network_error",
            "stream_fallback", "render_error");

    static String normalizeMetricType(String rawType) {
        return rawType != null && KNOWN_TYPES.contains(rawType) ? rawType : "other";
    }

    /** detail 上限 */
    static final int MAX_DETAIL_LENGTH = 256;

    private final ObjectProvider<MeterRegistry> registry;

    /** 按 type 缓存 Counter（同 DegradationRecorder 缓存形态） */
    private final ConcurrentHashMap<String, Counter> counters = new ConcurrentHashMap<>();

    public ClientEventController(ObjectProvider<MeterRegistry> registry) {
        this.registry = registry;
    }

    /** 上报请求体 record。 */
    public record ClientEventRequest(String type, String detail) {
    }

    /**
     * 客户端降级事件上报（fire-and-forget 友好：合法即 200，计数内存面）。
     *
     * @param request type/detail（detail 可空，正文不记录）
     */
    @PostMapping("/api/v1/client-events")
    public R<Void> report(@RequestBody ClientEventRequest request) {
        if (request == null || request.type() == null
                || !TYPE_PATTERN.matcher(request.type()).matches()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "type 不合法");
        }
        if (request.detail() != null && request.detail().length() > MAX_DETAIL_LENGTH) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "detail 过长");
        }
        // 不落库、不记录 detail 正文（只 debug type）
        log.debug("[ClientEvent] degraded report type={}", request.type());
        MeterRegistry meter = registry.getIfAvailable();
        if (meter != null) {
            String metricType = normalizeMetricType(request.type());
            counters.computeIfAbsent(metricType, t ->
                    Counter.builder("travel.client.degraded.total")
                            .tag("type", t)
                            .register(meter))
                    .increment();
        }
        return R.ok();
    }
}
