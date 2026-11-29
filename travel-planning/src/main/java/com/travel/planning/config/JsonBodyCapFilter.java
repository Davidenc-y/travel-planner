package com.travel.planning.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * CV-F7a（op1）：JSON 请求体上限过滤器——读取前按 Content-Length 拒绝（413+40001 JSON 体）；
 * csp-report 的 64KB 判定前移（读取前拒绝，原 controller 面读取后丢弃退役）。
 * 无 Content-Length 的 chunked 请求由 Spring 上游 max-swallow-size/server.max-http-request-size
 * 兜底（yml 增键随拍）。键 travel.http.max-json-body-bytes（默认 1MB=回退值面）。
 */
@Slf4j
public class JsonBodyCapFilter extends OncePerRequestFilter {

    private static final int CSP_BODY_LIMIT = 64 * 1024;

    private final int maxJsonBodyBytes;

    public JsonBodyCapFilter(int maxJsonBodyBytes) {
        this.maxJsonBodyBytes = maxJsonBodyBytes;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String uri = request.getRequestURI();
        // csp-report 先判后读（64KB）
        if (uri.contains("/csp-report")) {
            long len = request.getContentLengthLong();
            if (len > CSP_BODY_LIMIT) {
                log.warn("[BodyCap] csp-report 超长拒绝: uri={}, len={}", uri, len);
                reject(response);
                return;
            }
            chain.doFilter(request, response);
            return;
        }
        long len = request.getContentLengthLong();
        if (len > maxJsonBodyBytes) {
            log.warn("[BodyCap] JSON 请求体超限拒绝: uri={}, len={}, cap={}",
                    uri, len, maxJsonBodyBytes);
            reject(response);
            return;
        }
        chain.doFilter(request, response);
    }

    private static void reject(HttpServletResponse response) throws IOException {
        response.setStatus(413);
        response.setCharacterEncoding("UTF-8");
        response.setContentType("application/json");
        response.getWriter().write("{\"code\":40001,\"message\":\"请求体过大\"}");
    }
}
