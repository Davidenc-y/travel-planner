package com.travel.gateway.security;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import reactor.core.publisher.Mono;

/** CX-A5（S-6）：网关安全响应头（WebFlux 面）——nosniff/DENY/Referrer-Policy 恒加；
 *  Cache-Control: no-store 仅 /api/v1/auth/ 前缀或 401/403；HSTS 可选（默认不发）。
 *  开关 travel.security.headers-enabled（默认 true）=false 时零头。 */
@Order(-200)
public class SecurityHeadersWebFilter implements WebFilter {

    private final boolean enabled;
    private final boolean hstsEnabled;

    public SecurityHeadersWebFilter(boolean enabled, boolean hstsEnabled) {
        this.enabled = enabled;
        this.hstsEnabled = hstsEnabled;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, org.springframework.web.server.WebFilterChain chain) {
        if (enabled) {
            exchange.getResponse().getHeaders().add("X-Content-Type-Options", "nosniff");
            exchange.getResponse().getHeaders().add("X-Frame-Options", "DENY");
            exchange.getResponse().getHeaders().add("Referrer-Policy", "strict-origin-when-cross-origin");
            String path = exchange.getRequest().getPath().value();
            if (path != null && path.startsWith("/api/v1/auth/")) {
                addNoStore(exchange.getResponse());
            }
            if (hstsEnabled) {
                exchange.getResponse().getHeaders().add("Strict-Transport-Security",
                        "max-age=31536000; includeSubDomains");
            }
            // 审计修正：401/403 的 no-store 改在"响应提交前"写入——原 doOnSuccess 在链完成后才加头，
            // 而网关的 401（入口 JWT 拒绝）在下游已提交响应，提交后头为只读：加不上且可能抛异常
            exchange.getResponse().beforeCommit(() -> {
                HttpStatusCode status = exchange.getResponse().getStatusCode();
                if (status != null && (status.isSameCodeAs(HttpStatus.UNAUTHORIZED)
                        || status.isSameCodeAs(HttpStatus.FORBIDDEN))) {
                    addNoStore(exchange.getResponse());
                }
                return Mono.empty();
            });
        }
        return chain.filter(exchange);
    }

    /** 写入 no-store（已存在则不重复追加）。 */
    private static void addNoStore(ServerHttpResponse response) {
        if (!response.getHeaders().containsKey(HttpHeaders.CACHE_CONTROL)) {
            response.getHeaders().add(HttpHeaders.CACHE_CONTROL, "no-store");
        }
    }
}
