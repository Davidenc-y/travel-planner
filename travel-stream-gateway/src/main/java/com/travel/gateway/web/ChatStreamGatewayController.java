package com.travel.gateway.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.gateway.security.ReactiveJwtAuthFilter;
import com.travel.gateway.service.PlanningStreamClient;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;

import reactor.core.publisher.Mono;
import reactor.core.publisher.SignalType;

import java.util.concurrent.ConcurrentHashMap;

/**
 * V-3c：网关流式入口——POST /api/v1/chat/sessions/{sid}/messages/stream。
 *
 * <p>userId 取 V-3b 过滤器写入的 exchange attribute（缺位=过滤器未运行，防御性 401，
 * 正常路径过滤器已在入口前置拒绝）；请求体按原始字符串透传（不反序列化=P0⑬ 代码面）；
 * 响应 SSE 全元数据透传 + 心跳=planning 原生 keepalive 透传 + 元素间隔超时 + 断连取消
 * （下游取消传播至 WebClient 连接关闭）。</p>
 *
 * <p>CJ-B6/L-1：断连取消传播——浏览器断连（响应 body 内层 Flux 的 {@code SignalType.CANCEL}）
 * 触发轮级显式 DELETE 传播至 planning（复用既有 {@code PlanningStreamClient.cancelStream}）。
 * 类头注"断连取消=下游取消传播至 WebClient 连接关闭"仍真——连接关闭本就不等价轮取消
 * （CI E2E 无头 COMPLETED 实证），本单元补的是轮级显式 DELETE。开关
 * {@code travel.gateway.disconnect-cancel.enabled}（默认 true=修复断链缺陷，回退=false 即旧行为）。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/chat")
public class ChatStreamGatewayController {

    /** CJ-B6③：断连取消转发去重窗口（同 (sessionId,clientMessageId) 60s 一次；键控
     *  ConcurrentHashMap=skill 硬规则禁 ThreadLocal； opportunistic 清理防无界增长）。 */
    private static final ConcurrentHashMap<String, Long> LAST_CANCEL_AT = new ConcurrentHashMap<>();
    private static final long DEDUP_WINDOW_MS = 60_000L;
    /** CJ-B6②：rawBody 一次性 JSON 解析器（禁正则盲匹配跨字段=R8 律）。
     *  CR-B4：new ObjectMapper() → JsonUtils.getMapper() 单源收敛（JavaTimeModule 配置同构）。 */
    private static final ObjectMapper RAW_BODY_MAPPER = com.travel.common.util.JsonUtils.getMapper();

    private final PlanningStreamClient planningStreamClient;
    private final long responseTimeoutMs;
    private final boolean disconnectCancelEnabled;

    public ChatStreamGatewayController(PlanningStreamClient planningStreamClient,
                                       @Value("${travel.gateway.response-timeout-ms:330000}") long responseTimeoutMs,
                                       @Value("${travel.gateway.disconnect-cancel.enabled:true}") boolean disconnectCancelEnabled) {
        this.planningStreamClient = planningStreamClient;
        this.responseTimeoutMs = responseTimeoutMs;
        this.disconnectCancelEnabled = disconnectCancelEnabled;
    }

    @PostMapping("/sessions/{sessionId}/messages/stream")
    public Mono<ResponseEntity<Flux<DataBuffer>>> stream(
            @PathVariable String sessionId,
            @RequestBody String rawBody,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Request-Id", required = false) String clientRequestId,
            @RequestHeader(value = "Last-Event-ID", required = false) String clientLastEventId,
            ServerWebExchange exchange) {
        Long userId = exchange.getAttribute(ReactiveJwtAuthFilter.ATTR_USER_ID);
        if (userId == null || userId <= 0) {
            return Mono.just(ResponseEntity.status(HttpStatus.UNAUTHORIZED).build());
        }
        // 心跳=planning 原生 keepalive 透传（SseStreamAdapter 以 15s interval 合成进事件流，
        // 方案风险表"心跳与 planning 原生对齐"）；不叠加网关侧注入——merge+takeUntilOther
        // 双订阅结构对同步完成源存在竞态（单测①实证：other 先完成即取消主路零透传）。
        // 超时=元素间隔 330s（原生 15s 心跳持续喂流，静默 330s 判链路死亡）；
        // 断连取消=下游取消传播至 WebClient 连接关闭。
        // W-1b：X-Request-Id 透传（客户端未带由客户端层生成短 UUID；planning 零改动）。
        // BJ-audit2：DataBuffer 字节级透传（contentType 随上游；SSE 帧字节原样直达）；
        // 客户端 Accept 逐字转发（缺省 SSE 单值=BJ-7 前行为；JSON 模式经网关可达）。
        String clientAccept = exchange.getRequest().getHeaders().getFirst(HttpHeaders.ACCEPT);
        // CJ-B6①：挂点=响应 body 的内层 Flux（外层 Mono 在响应头就绪即完成、不承载断连信号）
        // ——doFinally 仅 SignalType.CANCEL 转发（R3 律：正常完成零误发）。
        String clientMessageId = extractClientMessageId(rawBody);
        return planningStreamClient
                .stream(sessionId, rawBody, authorization, clientRequestId, clientAccept, clientLastEventId)
                .map(resp -> {
                    Flux<DataBuffer> body = resp.getBody();
                    // CV-A5：上游响应头 X-Turn-Attempt（控制器铸造的尝试引用）——断连转发
                    // DELETE 时按同 ref 定向取消（planning 侧迟到/陈旧守卫的匹配依据）
                    String attemptRef = resp.getHeaders().getFirst("X-Turn-Attempt");
                    if (body != null && disconnectCancelEnabled && clientMessageId != null) {
                        body = body.doFinally(sig -> {
                            // CP-A5（F-1 Fix5）：断连面扩 ON_ERROR——上游错误关闭同样非正常完成，
                            // 不转发=断连信号丢失第三通道（除 CANCEL 外唯一非 COMPLETE 终止形态）；
                            // COMPLETE 禁误转发=R3 律保持；60s 去重先例不变
                            if (sig == SignalType.CANCEL || sig == SignalType.ON_ERROR) {
                                forwardCancel(sessionId, clientMessageId, attemptRef, authorization);
                            }
                        });
                    }
                    return ResponseEntity.status(resp.getStatusCode())
                            .headers(resp.getHeaders()).body(body);
                });
    }

    /** CJ-B6②：rawBody 轻量提取 clientMessageId（Jackson 一次解析；失败=跳过转发+DEBUG，
     *  禁正则盲匹配跨字段=R8 律）。 */
    private static String extractClientMessageId(String rawBody) {
        if (rawBody == null || rawBody.isBlank()) {
            return null;
        }
        try {
            JsonNode node = RAW_BODY_MAPPER.readTree(rawBody);
            String v = node.path("clientMessageId").asText(null);
            return (v == null || v.isBlank()) ? null : v;
        } catch (Exception e) {
            log.debug("[GatewayCancel] rawBody 解析失败，跳过断连取消转发: {}", e.toString());
            return null;
        }
    }

    /** CJ-B6③：断连取消转发——调 planningStreamClient.cancelStream（既有 DELETE 处理器同款
     *  委托路径，planning 端点=ChatController DELETE /sessions/{id}/messages/stream）；
     *  失败仅 WARN 不影响响应面（fire-and-forget subscribe）。 */
    private void forwardCancel(String sessionId, String clientMessageId, String attemptRef,
                               String authorization) {
        long now = System.currentTimeMillis();
        // CV-A5：去重键含尝试引用（cm#attemptRef）——新尝试的断连取消不被旧尝试窗口吞掉
        String key = sessionId + "|" + clientMessageId + "#" + attemptRef;
        Long last = LAST_CANCEL_AT.get(key);
        if (last != null && now - last < DEDUP_WINDOW_MS) {
            return;
        }
        if (LAST_CANCEL_AT.size() > 512) {
            LAST_CANCEL_AT.entrySet().removeIf(e -> now - e.getValue() >= DEDUP_WINDOW_MS);
        }
        LAST_CANCEL_AT.put(key, now);
        try {
            planningStreamClient.cancelStream(sessionId, clientMessageId, attemptRef, authorization)
                    .subscribe(r -> log.info("[GatewayCancel] 断连取消已转发: sessionId={} cmid={} planningStatus={}",
                                    sessionId, clientMessageId, r.getStatusCode()),
                            e -> log.warn("[GatewayCancel] 断连取消转发失败（不影响响应面）: sessionId={} cmid={} err={}",
                                    sessionId, clientMessageId, e.toString()));
        } catch (Exception e) {
            log.warn("[GatewayCancel] 断连取消转发异常: sessionId={} cmid={} err={}",
                    sessionId, clientMessageId, e.toString());
        }
    }

    /** CE-C4（D5-Step1）：GET 续连同路径透传（Last-Event-ID 头+Authorization；
     * R3-3 聚合转发=planning GET 为一次性小体状态帧）。前端续连路径=CF Step4（本轮零前端改动）。 */
    @GetMapping("/sessions/{sessionId}/messages/stream")
    public Mono<ResponseEntity<String>> getStream(
            @PathVariable String sessionId,
            @RequestHeader(value = "Last-Event-ID", required = false) String lastEventId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            ServerWebExchange exchange) {
        Long userId = exchange.getAttribute(ReactiveJwtAuthFilter.ATTR_USER_ID);
        if (userId == null || userId <= 0) {
            return Mono.just(ResponseEntity.status(HttpStatus.UNAUTHORIZED).build());
        }
        return planningStreamClient.getStream(sessionId, lastEventId, authorization);
    }

    /** CE-C4（D5-Step1）：DELETE 幂等终结同路径透传（query clientMessageId+Authorization；
     * 缺参放行 planning 原生 400，网关不代判）。 */
    @DeleteMapping("/sessions/{sessionId}/messages/stream")
    public Mono<ResponseEntity<String>> cancelStream(
            @PathVariable String sessionId,
            @RequestParam(value = "clientMessageId", required = false) String clientMessageId,
            @RequestHeader(value = "X-Turn-Attempt", required = false) String attemptRef,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            ServerWebExchange exchange) {
        Long userId = exchange.getAttribute(ReactiveJwtAuthFilter.ATTR_USER_ID);
        if (userId == null || userId <= 0) {
            return Mono.just(ResponseEntity.status(HttpStatus.UNAUTHORIZED).build());
        }
        // CV-A5：X-Turn-Attempt 透传（planning 侧按 ref 定向取消；缺头=planning 按回退开关裁决）
        return planningStreamClient.cancelStream(sessionId, clientMessageId, attemptRef, authorization);
    }
}
