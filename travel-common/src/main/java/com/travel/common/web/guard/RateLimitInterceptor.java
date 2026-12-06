package com.travel.common.web.guard;

import com.travel.common.util.JsonUtils;
import com.travel.common.result.R;
import com.travel.common.exception.ErrorCode;
import com.agentic.framework.core.guard.RateLimiter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 请求限流拦截器（F90；M6-9 P2 自 travel-common 迁移，行为不变）。
 *
 * <p>按 userId + 接口维度限流（消费 travel.rate-limit.per-minute 休眠配置）；
 * 超限返回 HTTP 429。放行逻辑与鉴权无关，仅做频率保护。</p>
 */
@Slf4j
public class RateLimitInterceptor implements HandlerInterceptor {

    /** M3-1：JWT 拦截器写入的请求级 userId（M16-1 起为唯一身份源，无头回退） */
    public static final String ATTR_USER_ID = "travel.userId";

    private final RateLimiter limiter;

    /** CJ-E2：匿名请求 per-IP 分桶开关（默认 false=现行为统一 anonymous 桶；true=桶键改
     *  anon:{remoteAddr}——直接 request.getRemoteAddr()，X-Forwarded-For 可伪造本批不采信
     *  〔不加信任开关〕；有身份路径零改动；生产翻转=审计段）。 */
    @org.springframework.beans.factory.annotation.Value("${travel.rate-limit.anonymous-per-ip:false}")
    private boolean anonymousPerIp;

    /** CW-S2：每用户全局桶每分钟配额（0=关，保持旧行为）。 */
    @org.springframework.beans.factory.annotation.Value("${travel.rate-limit.per-user-per-minute:0}")
    private int perUserPerMinute;

    private volatile RateLimiter globalUserLimiter;

    /** CX-B6：限流 429 指标（可选注入=零 ctor 涟漪；无 registry=零行为）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.beans.factory.ObjectProvider<io.micrometer.core.instrument.MeterRegistry> meterRegistryProvider;

    public RateLimitInterceptor(RateLimiter limiter) {
        this.limiter = limiter;
    }

    /** 开关覆盖面（包级=单测直设；生产由 @Value 绑定）。 */
    void setAnonymousPerIp(boolean anonymousPerIp) {
        this.anonymousPerIp = anonymousPerIp;
    }

    void setPerUserPerMinute(int perUserPerMinute) {
        this.perUserPerMinute = perUserPerMinute;
        this.globalUserLimiter = null;
    }

    private RateLimiter resolveGlobalUserLimiter() {
        if (perUserPerMinute <= 0) {
            return null;
        }
        RateLimiter g = this.globalUserLimiter;
        if (g == null) {
            synchronized (this) {
                g = this.globalUserLimiter;
                if (g == null) {
                    g = new RateLimiter(perUserPerMinute);
                    this.globalUserLimiter = g;
                }
            }
        }
        return g;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        String userId = resolveUserId(request);
        // CW-S2：优先使用 Spring MVC 路由模板（消除 /{id} 路径参数绕过分桶），取不到回退 requestURI
        Object pattern = request.getAttribute(
                org.springframework.web.servlet.HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        String routeKey = (pattern != null && !pattern.toString().isBlank())
                ? pattern.toString() : request.getRequestURI();
        String key = userId + ":" + routeKey;
        RateLimiter globalLimiter = resolveGlobalUserLimiter();
        // CX 维护窗修正（2026-12-06）：全局"每用户"桶只对已解析出身份的请求生效。匿名请求（无 JWT——
        // 含只带内部令牌的服务间调用与评测工具；knowledge 宿主不解析 JWT，其全部入站请求都是匿名）
        // 原先也并入同一个 global:anonymous 桶：DEPLOY 首次启用 60/min 后实测，规划宿主发往 knowledge 的
        // 检索/结构化查询与评测工具被压到每来源每分钟 60 次。匿名面仍受既有"每路由每来源"桶约束。
        Object identityAttr = request.getAttribute(ATTR_USER_ID);
        boolean identified = identityAttr != null && !identityAttr.toString().isBlank();
        if (!limiter.tryAcquire(key) || (globalLimiter != null && identified
                && !globalLimiter.tryAcquire("global:" + userId))) {
            log.warn("[RateLimit] 请求超限被拦截: key={}", key);
            try {
                io.micrometer.core.instrument.MeterRegistry registry =
                        meterRegistryProvider == null ? null : meterRegistryProvider.getIfAvailable();
                if (registry != null) {
                    // CX-B6：限流 429 指标（scope=匿名/已登录；best-effort）
                    io.micrometer.core.instrument.Counter.builder("travel.ratelimit.rejected.total")
                            .tag("scope", userId == null || userId.isBlank() ? "anonymous" : "authenticated")
                            .register(registry)
                            .increment();
                }
            } catch (Exception ignored) {
                // 观测面失败不阻断
            }
            response.setStatus(429);
            response.setContentType("application/json;charset=UTF-8");
            // M16-2：错误码与文案单源于 ErrorCode.RATE_LIMITED（消除与枚举的双源漂移）
            response.getWriter().write(JsonUtils.toJson(
                    R.fail(ErrorCode.RATE_LIMITED.code(), ErrorCode.RATE_LIMITED.message())));
            return false;
        }
        return true;
    }

    private String resolveUserId(HttpServletRequest request) {
        Object attr = request.getAttribute(ATTR_USER_ID);
        if (attr != null && !attr.toString().isBlank()) {
            return attr.toString();
        }
        // M16-1：不再采信可伪造的 X-User-Id 头（与鉴权 JWT 单源对齐）；无身份请求共享 anonymous 桶
        if (anonymousPerIp) {
            // CJ-E2：per-IP 分桶（直取 remoteAddr；XFF 可伪造不采信——本批不加信任开关）
            return "anon:" + request.getRemoteAddr();
        }
        return "anonymous";
    }
}
