package com.travel.gateway.security;

import com.agentic.framework.core.namespace.AgenticNamespaceKeys;
import com.travel.common.auth.TokenAuthService;
import com.agentic.framework.core.AgenticNamespace;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.beans.factory.annotation.Value;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.nio.charset.StandardCharsets;

/**
 * V-3b：网关 JWT 认证过滤器（原 travel-stream-webflux ReactiveJwtAuthFilter 适配）。
 *
 * <p>与旧实现的语义差异（02 方案 V-3b：网关是边界）：旧过滤器不阻断（缺/无效 token
 * 放行，由控制器抛 40101）；网关必须在入口前置拒绝——无 token/无效/过期→401，
 * 白名单 {@code /actuator/health}（含 liveness/readiness 子路径；CR-B3 由 /actuator/**
 * 收窄——部署探针口径，其余 actuator 端点入鉴权）放行（探活端点不携带用户凭证）。</p>
 *
 * <p>{@code validateAccessToken} 为同步 CPU 型 JWT 解析，经 {@code boundedElastic}
 * 包裹避免占用 Netty EventLoop（02 方案风险表"网关 JWT reactive 包装阻塞"缓解项）；
 * 校验通过后 userId 写 exchange attribute（非 ThreadLocal，符合响应式模型，沿旧实现）。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReactiveJwtAuthFilter implements WebFilter {

    public static final String ATTR_USER_ID = ReactiveJwtAuthFilter.class.getName() + ".userId";

    private static final String BEARER_PREFIX = "Bearer ";

    private static final String ACTUATOR_PREFIX = "/actuator/health/";

    private final TokenAuthService tokenAuthService;
    private final ReactiveStringRedisTemplate redisTemplate;
    /** BU-14③：ns 拼接键域（与 Registry/宿主同 ns；缺省 travel 逐字节等价 planning 键形） */
    @Value("${agentic.namespace}")
    private String namespace = "travel";

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String path = exchange.getRequest().getPath().value();
        // CR-B3：actuator 放行面收窄——/actuator/** 前缀放行 → 仅 /actuator/health（含
        // liveness/readiness 子路径）放行（部署探针口径）；其余 actuator 端点入鉴权。
        if (path.equals("/actuator/health") || path.startsWith(ACTUATOR_PREFIX)) {
            return chain.filter(exchange);
        }
        // AW-1：CORS 预检放行——OPTIONS 预检协议上不携带凭证，交由 GatewayCorsFilter 应答；
        // 非预检请求鉴权语义零变化
        if (exchange.getRequest().getMethod() == HttpMethod.OPTIONS) {
            return chain.filter(exchange);
        }
        // BC-2：Swagger 文档路径放行（生产 SPRINGDOC_ENABLED=false 时 springdoc 零注册，路径自然 404）
        if (path.startsWith("/v3/api-docs") || path.startsWith("/swagger-ui")
                || path.equals("/doc.html") || path.startsWith("/webjars")) {
            return chain.filter(exchange);
        }
        String auth = exchange.getRequest().getHeaders().getFirst("Authorization");
        if (auth == null || !auth.startsWith(BEARER_PREFIX)) {
            return unauthorized(exchange, "missing bearer token");
        }
        String token = auth.substring(BEARER_PREFIX.length()).trim();
        return Mono.fromCallable(() -> {
                    // M21-4：只接受 access 类型（与旧实现一致）；-1=无效/过期哨兵——
                    // fromCallable 返回 null 即空 Mono，flatMap 会被整体跳过（静默放行），禁用 null
                    return tokenAuthService.validateAccessToken(token)
                            ? tokenAuthService.getUserIdFromToken(token) : -1L;
                })
                .subscribeOn(Schedulers.boundedElastic())
                // 错误恢复只覆盖 token 解析；不得吞掉下游业务响应/异常。
                .onErrorResume(e -> {
                    log.warn("[GatewayAuth] token 校验异常: {}", e.getMessage());
                    return Mono.just(-2L);
                })
                .flatMap(userId -> {
                    if (userId == null || userId <= 0) {
                        return unauthorized(exchange, userId != null && userId == -2L
                                ? "token validation error" : "invalid or expired token");
                    }
                    exchange.getAttributes().put(ATTR_USER_ID, userId);
                    // BU-14③/BV-4：jti 吊销黑名单响应式直查（ns 拼接，与 planning 键形一致；
                    // Redis 不可达=安全关闭，拒绝 token）
                    String jti;
                    try {
                        jti = tokenAuthService.getJti(token);
                    } catch (Exception e) {
                        log.warn("[GatewayAuth] jti 解析异常: {}", e.getMessage());
                        return unauthorized(exchange, "token validation error");
                    }
                    String blacklistKey = AgenticNamespace.of(namespace).prefix() + "jwt:blacklist:" + jti;
                    return redisTemplate.hasKey(blacklistKey)
                            .onErrorReturn(Boolean.TRUE)
                            .flatMap(revoked -> Boolean.TRUE.equals(revoked)
                                    ? unauthorized(exchange, "token revoked")
                                    : chain.filter(exchange));
                });
    }

    private Mono<Void> unauthorized(ServerWebExchange exchange, String reason) {
        log.info("[GatewayAuth] 401: path={}, reason={}", exchange.getRequest().getPath(), reason);
        var response = exchange.getResponse();
        response.setStatusCode(HttpStatus.UNAUTHORIZED);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        byte[] body = ("{\"code\":401,\"message\":\"" + reason + "\"}")
                .getBytes(StandardCharsets.UTF_8);
        return response.writeWith(Mono.just(response.bufferFactory().wrap(body)));
    }
}
