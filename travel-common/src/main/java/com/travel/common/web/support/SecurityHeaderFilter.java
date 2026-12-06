package com.travel.common.web.support;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/** CX-A5（S-6）：安全响应头单源（servlet 宿主）——nosniff/DENY/Referrer-Policy 恒加；
 *  Cache-Control: no-store 仅 /api/v1/auth/ 前缀或 401/403；HSTS 可选（默认不发）。
 *  开关 travel.security.headers-enabled（默认 true）=false 时零头（回退旧行为）。 */
public class SecurityHeaderFilter extends OncePerRequestFilter {

    private final boolean enabled;
    private final boolean hstsEnabled;

    public SecurityHeaderFilter(boolean enabled, boolean hstsEnabled) {
        this.enabled = enabled;
        this.hstsEnabled = hstsEnabled;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        if (enabled) {
            response.setHeader("X-Content-Type-Options", "nosniff");
            response.setHeader("X-Frame-Options", "DENY");
            response.setHeader("Referrer-Policy", "strict-origin-when-cross-origin");
            String path = request.getRequestURI();
            if (path != null && path.startsWith("/api/v1/auth/")) {
                response.setHeader("Cache-Control", "no-store");
            }
            if (hstsEnabled) {
                response.setHeader("Strict-Transport-Security", "max-age=31536000; includeSubDomains");
            }
        }
        filterChain.doFilter(request, response);
        if (enabled) {
            int status = response.getStatus();
            if (status == 401 || status == 403) {
                response.setHeader("Cache-Control", "no-store");
            }
        }
    }
}
