package com.travel.gateway.service;

import com.travel.common.config.GrayFlags;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.SignalType;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import reactor.core.publisher.Mono;

/**
 * V-3c：planning 流式客户端——网关唯一出站通道。
 *
 * <p>纯传输层（P0⑬ 代码面）：SSE 事件按 {@code ServerSentEvent<String>} 全元数据透传
 * ——event 名/id/data 不解析不改造（planning 事件名 thinking/token/done/error 是前端
 * 协议，丢名即断链；方案字面 {@code Flux<String>} 仅取 data 会丢元数据，留痕偏离）；
 * 请求体按原始字符串透传（不反序列化），禁 import 任何 chat-stream/chat-domain 类型。</p>
 *
 * <p>断连取消：浏览器侧取消沿 Reactor 链传播至 WebClient 底层连接关闭，planning
 * SseEmitter 感知断连后走其原生清理，网关无需额外注册回调。</p>
 */
@Slf4j
@Component
public class PlanningStreamClient {

    /** W-1b：转发观测 Timer 名与请求关联 ID 头名。 */
    static final String TIMER_FORWARD = "travel.gateway.stream.forward"; // CV-H8c⑥：travel. 业务前缀统一
    static final String HEADER_REQUEST_ID = "X-Request-Id";
    /** CV-A5（E-188）：轮次尝试引用头名（planning 响应头 → 网关 → 断连转发 DELETE 同名回传）。 */
    static final String HEADER_TURN_ATTEMPT = "X-Turn-Attempt";
    /** CX 实弹修正（2026-12-07）：断线续读——客户端的 Last-Event-ID 须转给 planning（同键重放时只回后续事件）。 */
    static final String HEADER_LAST_EVENT_ID = "Last-Event-ID";
    static final String STREAM_URI = "/api/v1/chat/sessions/{sessionId}/messages/stream";

    private final WebClient webClient;
    private final long responseTimeoutMs;
    private final String internalToken;

    /** X-2c：服务名模式开关（空/空白=URL 模式现状零行为；单测直连未注入=null 同 URL 模式）。 */
    @Value("${travel.gateway.planning-service-name:}")
    private String planningServiceName;

    /** X-2c：@LoadBalanced 限定 builder（容器注入；独立构造/无该限定 Bean 时=null → 回落 URL 模式）。 */
    @Autowired(required = false)
    @LoadBalanced
    private WebClient.Builder loadBalancedBuilder;

    /** X-2c：service-name 模式惰性客户端（null=未构造，构造后缓存）。 */
    private volatile WebClient serviceModeClient;

    /** W-1b：转发时长 Timer（缺省自给 registry=无 MeterRegistry Bean 时零依赖可用；装配后切官方 registry）。 */
    private volatile MeterRegistry meterRegistry = new SimpleMeterRegistry();
    private volatile Timer forwardTimer = newForwardTimer();

    @Autowired(required = false)
    void adoptMeterRegistry(MeterRegistry registry) {
        if (registry != null && registry != this.meterRegistry) {
            this.meterRegistry = registry;
            this.forwardTimer = newForwardTimer();
        }
    }

    private Timer newForwardTimer() {
        return Timer.builder(TIMER_FORWARD)
                .description("planning SSE 转发时长（W-1b）")
                .register(meterRegistry);
    }

    public PlanningStreamClient(
            @Value("${travel.gateway.planning-base-url:http://localhost:8081}") String planningBaseUrl,
            @Value("${travel.gateway.response-timeout-ms:330000}") long responseTimeoutMs,
            @Value("${travel.internal.token:}") String internalToken) {
        this.webClient = WebClient.builder().baseUrl(planningBaseUrl).build();
        this.responseTimeoutMs = responseTimeoutMs;
        this.internalToken = internalToken;
    }

    /**
     * 转发流：POST {base}/api/v1/chat/sessions/{sessionId}/messages/stream。
     *
     * <p>头组合实读实证（轮 125 前置核验）：planning stream 端点受 JwtAuthInterceptor
     * 保护（WebConfig 排除名单仅 writeback/brief/weather 桥，无此路径）——必须转发
     * 客户端 Authorization（网关与 planning 同 jwt.secret，两侧双重校验）；
     * X-Internal-Token 按方案注入（值取与 planning 同名键 {@code travel.internal.token}，
     * 供端点未来收敛内部校验时零改网关）。超时=元素间隔（planning 原生 15s keepalive
     * 持续喂流，静默 330s 判链路死亡）。</p>
     *
     * <p>W-1b：X-Request-Id 透传（客户端未带则生成 8 位短 UUID，见
     * {@link #forwardHeaders(String, String, String, String)}）；转发观测=Timer 记时长 +
     * {@code [GatewayForward]} 终态日志（ok/error/cancel），planning 侧零改动。</p>
     *
     * <p>BJ-audit2（2026-10-11）：修复 BJ-7 exchangeToMono 断流——包装 Mono 完成时 body
     * 未被订阅，WebClient 契约将其排空释放，后续订阅读到空管道（实弹：头部 200 提交后
     * size_download=0）。改用 {@code retrieve().toEntityFlux(DataBuffer)} 字节级透传：
     * 生命周期由 Spring 官方 API 托管，且 SSE 帧全元数据字节原样直达（比 ServerSentEvent
     * 解码-重序列化更纯，P0⑬ 透传语义强化）；Accept 逐字转发客户端值（缺省 SSE 单值=
     * BJ-7 前行为），JSON 模式经网关可达（E-88 双形态）。</p>
     */
    public Mono<ResponseEntity<Flux<DataBuffer>>> stream(String sessionId, String rawBody,
                                                          String userAuthorization, String clientRequestId,
                                                          String clientAccept) {
        return stream(sessionId, rawBody, userAuthorization, clientRequestId, clientAccept, null);
    }

    /**
     * CX 实弹修正（2026-12-07）：带客户端 Last-Event-ID 的转发。此前网关在 POST 上不转发该头——页面断线重连时
     * 虽然带了 Last-Event-ID，planning 收不到，只能从头整体重放，已收到的部分被重复追加。
     */
    public Mono<ResponseEntity<Flux<DataBuffer>>> stream(String sessionId, String rawBody,
                                                          String userAuthorization, String clientRequestId,
                                                          String clientAccept, String clientLastEventId) {
        long startMs = System.currentTimeMillis();
        return resolveClient().post()
                .uri(STREAM_URI, sessionId)
                .headers(h -> h.addAll(forwardHeaders(userAuthorization, internalToken, clientRequestId, clientAccept, clientLastEventId)))
                .bodyValue(rawBody)
                .retrieve()
                .toEntityFlux(DataBuffer.class)
                .map(entity -> ResponseEntity.status(entity.getStatusCode())
                        // CX 实弹修正（2026-12-07）：下游实体重建时此前只带 Content-Type，上游
                        // X-Turn-Attempt 在网关被丢弃——控制器读不到尝试引用，断连转发的 DELETE
                        // 无头到达 planning，被 requires-attempt 守卫当空操作（定向取消链端到端失效）
                        .headers(passThroughHeaders(entity.getHeaders()))
                        .contentType(entity.getHeaders().getContentType() != null
                                ? entity.getHeaders().getContentType() : MediaType.TEXT_EVENT_STREAM)
                        .body(instrument(
                                entity.getBody().timeout(Duration.ofMillis(responseTimeoutMs)),
                                startMs)))
                .onErrorResume(WebClientResponseException.class, ex -> {
                    ResponseEntity<Flux<DataBuffer>> mapped = downstreamError(ex);
                    return Mono.just(ResponseEntity.status(mapped.getStatusCode())
                            .headers(mapped.getHeaders())
                            .body(instrument(mapped.getBody(), startMs)));
                })
                // CE-C3（D4 声明增强面）：连接层异常（连接拒绝/发现失败，LB retry 耗尽后到达）
                // → 503+Retry-After（原样上抛经控制器变 500=行为改变即声明面本身）；POST 重复
                // 由 clientMessageId 幂等 40904 兜底；驱逐窗自愈=spring.cloud.loadbalancer.retry
                // 五键。回滚=revert 本分支。
                .onErrorResume(WebClientRequestException.class, ex -> {
                    log.warn("[GatewayForward] 连接层失败→503+Retry-After: {}", ex.getMessage());
                    return Mono.just(ResponseEntity.status(503)
                            .header(HttpHeaders.RETRY_AFTER, "2")
                            .contentType(MediaType.APPLICATION_JSON)
                            .body(instrument(Flux.empty(), startMs)));
                });
    }

    /**
     * CE-C4（D5-Step1/R3-3）：GET 续连聚合转发——planning GET=一次性小体状态告知帧
     * （404=开关关 / 204=无在途 / 200=SSE 静态帧字符串），聚合
     * {@code Mono<ResponseEntity<String>>} 即可（仅 POST 保持 DataBuffer 字节流式透传）；
     * Last-Event-ID+Authorization 透传；exchangeToMono=任意状态码原样透传（404 语义不吞）；
     * 连接层异常→503+Retry-After（同 C3 声明面）。
     */
    public Mono<ResponseEntity<String>> getStream(String sessionId, String lastEventId,
                                                  String userAuthorization) {
        return resolveClient().get()
                .uri(STREAM_URI, sessionId)
                .headers(h -> {
                    if (userAuthorization != null && !userAuthorization.isBlank()) {
                        h.set(HttpHeaders.AUTHORIZATION, userAuthorization);
                    }
                    if (lastEventId != null && !lastEventId.isBlank()) {
                        h.set("Last-Event-ID", lastEventId.trim());
                    }
                })
                .exchangeToMono(response -> response.toEntity(String.class))
                .onErrorResume(WebClientRequestException.class, ex -> {
                    log.warn("[GatewayForward] GET 连接层失败→503+Retry-After: {}", ex.getMessage());
                    return Mono.just(ResponseEntity.status(503)
                            .header(HttpHeaders.RETRY_AFTER, "2")
                            .build());
                });
    }

    /**
     * CE-C4（D5-Step1）：DELETE 幂等终结聚合转发（query clientMessageId 透传；planning
     * 语义=取消在途/无在途皆 200 幂等）；缺参放行 planning 原生 400（canonical 形态不网关代判）。
     */
    public Mono<ResponseEntity<String>> cancelStream(String sessionId, String clientMessageId,
                                                     String attemptRef, String userAuthorization) {
        return resolveClient().delete()
                .uri(b -> b.path(STREAM_URI).queryParam("clientMessageId",
                        clientMessageId == null ? "" : clientMessageId).build(sessionId))
                .headers(h -> {
                    // CV-A5：尝试引用头透传（planning deleteStream 迟到/陈旧守卫的匹配依据）
                    if (attemptRef != null && !attemptRef.isBlank()) {
                        h.set(HEADER_TURN_ATTEMPT, attemptRef);
                    }
                    if (userAuthorization != null && !userAuthorization.isBlank()) {
                        h.set(HttpHeaders.AUTHORIZATION, userAuthorization);
                    }
                })
                .exchangeToMono(response -> response.toEntity(String.class))
                .onErrorResume(WebClientRequestException.class, ex -> {
                    log.warn("[GatewayForward] DELETE 连接层失败→503+Retry-After: {}", ex.getMessage());
                    return Mono.just(ResponseEntity.status(503)
                            .header(HttpHeaders.RETRY_AFTER, "2")
                            .build());
                });
    }

    /**
     * 下游非 2xx 原样透传：状态码、Content-Type 与响应字节不得被网关改写为 500。
     * 安全预检 403/限流 429 等业务错误必须保留原始语义供前端展示与排障。
     */
    static ResponseEntity<Flux<DataBuffer>> downstreamError(WebClientResponseException ex) {
        byte[] body = ex.getResponseBodyAsByteArray();
        Flux<DataBuffer> flux = body.length == 0
                ? Flux.empty()
                : Flux.just(DefaultDataBufferFactory.sharedInstance.wrap(body));
        MediaType contentType = ex.getHeaders().getContentType();
        return ResponseEntity.status(ex.getStatusCode())
                .contentType(contentType != null ? contentType : MediaType.APPLICATION_JSON)
                .body(flux);
    }

    /**
     * CX 实弹修正（2026-12-07）：上游响应里须透传给客户端的头——仅 {@value #HEADER_TURN_ATTEMPT}
     * （CV-A5 尝试引用；断连转发 DELETE 的定向取消依据）。逐键白名单而非整表复制：
     * Transfer-Encoding/Content-Length 等逐跳头由下游容器自行决定。
     * 包级可见供单测直连（V-1 范式）。
     */
    static HttpHeaders passThroughHeaders(HttpHeaders upstream) {
        HttpHeaders out = new HttpHeaders();
        String attemptRef = upstream == null ? null : upstream.getFirst(HEADER_TURN_ATTEMPT);
        if (attemptRef != null && !attemptRef.isBlank()) {
            out.set(HEADER_TURN_ATTEMPT, attemptRef);
        }
        return out;
    }

    /** 转发观测（Timer+[GatewayForward] 终态日志）——原 stream() doFinally 语义原样迁入 */
    private <T> Flux<T> instrument(Flux<T> body, long startMs) {
        return body.doFinally(sig -> {
            long elapsedMs = System.currentTimeMillis() - startMs;
            forwardTimer.record(elapsedMs, TimeUnit.MILLISECONDS);
            log.info("[GatewayForward] uri={}, status={}, elapsedMs={}",
                    STREAM_URI, signalStatus(sig), elapsedMs);
        });
    }

    /**
     * X-2c：客户端解析——service-name 空/空白=现状 {@code webClient}（URL 模式构造逐字不动）；
     * 非空=经 @LoadBalanced builder 以 {@code http://{service-name}} 为基座（服务发现负载均衡，
     * 仅审计实弹开启）。builder 缺失时回落 URL 模式（live-fire 误配置保护）。
     * 包级可见供单测直连（V-1 范式）。
     */
    WebClient resolveClient() {
        if (planningServiceName == null || planningServiceName.isBlank()) {
            return webClient;
        }
        if (loadBalancedBuilder == null) {
            return webClient;
        }
        WebClient client = serviceModeClient;
        if (client == null) {
            client = loadBalancedBuilder.baseUrl("http://" + planningServiceName.trim()).build();
            serviceModeClient = client;
        }
        return client;
    }

    /** X-2c：负载均衡 builder 定义（嵌套配置随包扫描；service-name 空=此 Bean 惰性零行为）。 */
    @Configuration(proxyBeanMethods = false)
    static class LoadBalancedBuilderConfig {

        @Bean
        @LoadBalanced
        WebClient.Builder planningLoadBalancedBuilder() {
            return WebClient.builder();
        }
    }

    /** W-1b：doFinally 终态归一（ok/error/cancel；其余信号类型小写原名）。 */
    private static String signalStatus(SignalType sig) {
        if (sig == SignalType.ON_COMPLETE) {
            return "ok";
        }
        if (sig == SignalType.ON_ERROR) {
            return "error";
        }
        if (sig == SignalType.CANCEL) {
            return "cancel";
        }
        return sig.name().toLowerCase();
    }

    /**
     * 转发头组合：Accept 逐字转发客户端值（缺省 text/event-stream 单值=BJ-7 前行为；
     * 客户端发 dual/json 时 planning 按 E-88 协商，JSON 模式经网关可达）+ Content-Type
     * json + 客户端 Authorization 转发 + X-Internal-Token
     * （{@link GrayFlags#HEADER_INTERNAL_TOKEN}）注入。空 internalToken 不落头（不发假
     * 凭证）；包级可见供单测直连（V-1 范式）。
     */
    static HttpHeaders forwardHeaders(String userAuthorization, String internalToken, String clientAccept) {
        HttpHeaders headers = new HttpHeaders();
        String accept = (clientAccept == null || clientAccept.isBlank())
                ? MediaType.TEXT_EVENT_STREAM_VALUE : clientAccept.trim();
        headers.set(HttpHeaders.ACCEPT, accept);
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (userAuthorization != null && !userAuthorization.isBlank()) {
            headers.set(HttpHeaders.AUTHORIZATION, userAuthorization);
        }
        if (internalToken != null && !internalToken.isBlank()) {
            headers.set(GrayFlags.HEADER_INTERNAL_TOKEN, internalToken);
        }
        return headers;
    }

    /**
     * W-1b：转发头组合 + X-Request-Id 落头——客户端已带则逐字透传（端到端关联锚点），
     * 未带/空白则生成 8 位短 UUID（网关侧可关联回溯，planning 侧不读则无害）。
     * 包级可见供单测直连。
     */
    static HttpHeaders forwardHeaders(String userAuthorization, String internalToken, String clientRequestId, String clientAccept) {
        HttpHeaders headers = forwardHeaders(userAuthorization, internalToken, clientAccept);
        if (clientRequestId != null && !clientRequestId.isBlank()) {
            headers.set(HEADER_REQUEST_ID, clientRequestId);
        } else {
            headers.set(HEADER_REQUEST_ID, UUID.randomUUID().toString().replace("-", "").substring(0, 8));
        }
        return headers;
    }

    /** CX 实弹修正（2026-12-07）：转发头 + 客户端 Last-Event-ID（空白=不落头=旧行为）。包级可见供单测直连。 */
    static HttpHeaders forwardHeaders(String userAuthorization, String internalToken, String clientRequestId,
                                      String clientAccept, String clientLastEventId) {
        HttpHeaders headers = forwardHeaders(userAuthorization, internalToken, clientRequestId, clientAccept);
        if (clientLastEventId != null && !clientLastEventId.isBlank()) {
            headers.set(HEADER_LAST_EVENT_ID, clientLastEventId.trim());
        }
        return headers;
    }
}
