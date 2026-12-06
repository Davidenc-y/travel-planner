package com.travel.planning.config;

import com.travel.planning.util.auth.AdminAccessInterceptor;
import com.travel.planning.util.auth.JwtAuthInterceptor;
import com.travel.common.web.guard.RateLimitInterceptor;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Web MVC 配置（F68/B3-2）：注册 JWT 认证拦截器。
 *
 * <p>对 /api/** 生效，公开端点（注册/登录/刷新 Token）排除；
 * 拦截器只负责"有 token 则注入身份"，不强制阻断（控制器 AuthUtils 兜底校验
 * 抛 40101；M16-1 起身份仅认 accessToken，无显式回退通道）。</p>
 */
@Configuration
@RequiredArgsConstructor
public class WebConfig implements WebMvcConfigurer {

    private final JwtAuthInterceptor jwtAuthInterceptor;
    // F90：请求限流（按 userId+接口，消费 travel.rate-limit.per-minute）
    private final RateLimitInterceptor rateLimitInterceptor;
    // BY-4e：admin 面纵深第二层（/api/v1/admin/**，JwtAuth 后置；控制器逐方法校验保留）
    private final AdminAccessInterceptor adminAccessInterceptor;

    /**
     * CS-E5：CORS 单源化（F87/F92 白名单语义随迁 CorsMappingsHelper——
     * 逗号分隔精确 origin+local 通配叠加面；allowed-origins/local-origins-enabled/
     * allowed-methods 三键 Environment 直读等价，行为逐字节保持）。
     */
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.core.env.Environment env;

    // Y-2b：旧限流拦截器退役开关（显式登记现状值=true=注册，缺省=true 字节等价）；
    // 置 false=退役注册点（Bean 保留不阻断启动），限流交 SENTINEL_ENABLED 主闸开启后的
    // starter 内建 Web 埋点——双轨三态语义见方案 §一 Y-2b
    @Value("${travel.rate-limit.enabled:true}")
    private boolean rateLimitEnabled;

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        // CS-E5：单源注册（planning=单 mapping /api/** 六方法）。
        // M28-9：PATCH 必须在允许方法内——行程标题重命名用 PATCH，缺失时预检
        // 响应的 Allow-Methods 不含 PATCH，浏览器拦截实际请求（前端表现为 Network Error）
        com.travel.common.config.CorsMappingsHelper.register(env, registry,
                "GET,POST,PUT,DELETE,PATCH,OPTIONS", "/api/**");
    }

    /** CV-F7a（op1）：JSON 请求体上限过滤器注册（读取前 Content-Length 判定；
     *  csp-report 64KB 先判后读前移）。 */
    @org.springframework.context.annotation.Bean
    public org.springframework.boot.web.servlet.FilterRegistrationBean<JsonBodyCapFilter> jsonBodyCapFilter(
            @org.springframework.beans.factory.annotation.Value("${travel.http.max-json-body-bytes:1048576}") int cap) {
        org.springframework.boot.web.servlet.FilterRegistrationBean<JsonBodyCapFilter> reg =
                new org.springframework.boot.web.servlet.FilterRegistrationBean<>(
                        new JsonBodyCapFilter(cap));
        reg.addUrlPatterns("/api/*");
        reg.setOrder(1);
        return reg;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        if (rateLimitEnabled) {
            // CV-F5（op5）：order(2)=JWT 后置（先解析 userId 再按用户桶限流）
            registry.addInterceptor(rateLimitInterceptor).order(2)
                    .addPathPatterns("/api/**");
        }
        // CV-F5（op5）：order(1)=JWT 先行（解析 userId 落 request attribute）
        registry.addInterceptor(jwtAuthInterceptor).order(1)
                .addPathPatterns("/api/**")
                .excludePathPatterns(
                        "/api/v1/auth/register",
                        "/api/v1/auth/login",
                        "/api/v1/auth/refresh",
                        // M22-1：进程间回写桥走 X-Internal-Token（M21-2 fail-closed），不走用户 Bearer
                        "/api/v1/itineraries/chat-writeback",
                        // M26-F2：webflux 内部桥（CF-D1 brief 退役；余会话行程/天气；X-Internal-Token fail-closed）
                        "/api/v1/itineraries/chat-session-itineraries",
                        "/api/v1/itineraries/chat-weather",
                        // M25（E5）：分享公开只读面（授权=签名 token；匿名限流面覆盖）
                        "/api/v1/share/**",
                        // D-3a（E-19③）：CSP violation 公网上报 collector（匿名证据通道；限频 /api/** 全局粒度保留覆盖）
                        "/api/v1/csp-report",
                        // AA-2（T4）：sendBeacon 无法携带 Authorization——幂等预写匿名面
                        // （body 内 accessToken 由 ChatTurnPrewriteService 自校验，同 TokenAuthService 链）
                        "/api/v1/chat/turns/prewrite",
                        // CP-A6（F-1 Fix6）：刷新场景 sendBeacon interrupt 匿名面（恰一新增端点=
                        // 02 白名单⑤授权候选；body accessToken 由 ChatController.requireBeaconIdentity
                        // 自校验，同 TokenAuthService+黑名单链）
                        // CX-B2：内部意图直打端点（恰一新增端点=CX-B2；JWT 排除后由控制器内
                        // InternalTokenSupport.requireValid fail-closed 校验，开关默认关）
                        "/api/v1/internal/**",
                        "/api/v1/chat/turns/interrupt-beacon");
        // BY-4e：admin 面纵深第二层——校验 AdminAccessService.isAdmin（40307 拒绝；控制器逐方法
        // 校验保留=双校验幂等）。
        // CV 审计修复（P0：管理控制台全员 40307）：拦截器执行序按 order 值而非注册序——CV-F5 给 JWT
        // 显式 order(1)、限流 order(2) 之后，本拦截器（缺省 order=0）反而排到 JWT 之前运行，
        // 用户上下文尚未注入=恒"匿名"→ 一切管理员被拒。显式 order(3)=JWT(1)、限流(2) 之后。
        registry.addInterceptor(adminAccessInterceptor).order(3)
                .addPathPatterns("/api/v1/admin/**");
    }

    /** CX-A5（S-6）：安全响应头注册（HIGHEST_PRECEDENCE+10；开关默认 true，false=零头旧行为；HSTS 默认不发）。 */
    @org.springframework.context.annotation.Bean
    public org.springframework.boot.web.servlet.FilterRegistrationBean<com.travel.common.web.support.SecurityHeaderFilter> securityHeaderFilterRegistration(
            @org.springframework.beans.factory.annotation.Value("${travel.security.headers-enabled:true}") boolean headersEnabled,
            @org.springframework.beans.factory.annotation.Value("${travel.security.hsts-enabled:false}") boolean hstsEnabled) {
        org.springframework.boot.web.servlet.FilterRegistrationBean<com.travel.common.web.support.SecurityHeaderFilter> reg =
                new org.springframework.boot.web.servlet.FilterRegistrationBean<>(
                        new com.travel.common.web.support.SecurityHeaderFilter(headersEnabled, hstsEnabled));
        reg.addUrlPatterns("/*");
        reg.setOrder(org.springframework.core.Ordered.HIGHEST_PRECEDENCE + 10);
        return reg;
    }
}
