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
     * F87/F92：前端跨域白名单（travel-frontend Next.js）。
     * 逗号分隔精确 origin；并始终叠加 http://localhost:* 与 http://127.0.0.1:*
     * 通配（开发任意端口，如 3000/3100），杜绝"前端换端口 → 登录 Net Error"。
     */
    @Value("${travel.cors.allowed-origins:http://localhost:3000,http://127.0.0.1:3000,http://localhost:3100,http://127.0.0.1:3100}")
    private String allowedOrigins;

    // Y-2b：旧限流拦截器退役开关（显式登记现状值=true=注册，缺省=true 字节等价）；
    // 置 false=退役注册点（Bean 保留不阻断启动），限流交 SENTINEL_ENABLED 主闸开启后的
    // starter 内建 Web 埋点——双轨三态语义见方案 §一 Y-2b
    @Value("${travel.rate-limit.enabled:true}")
    private boolean rateLimitEnabled;

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/api/**")
                .allowedOriginPatterns(mergeOrigins())
                // M28-9：PATCH 必须在允许方法内——行程标题重命名用 PATCH，缺失时预检
                // 响应的 Allow-Methods 不含 PATCH，浏览器拦截实际请求（前端表现为 Network Error）
                .allowedMethods("GET", "POST", "PUT", "DELETE", "PATCH", "OPTIONS")
                .allowedHeaders("*")
                .allowCredentials(true)
                .maxAge(3600);
    }

    /** BW-10⑭：本机 origin 附加开关（CO-C6：默认 true→false 对齐 committed yml false——
     *  E-175 码内默认与 committed 值同值律顺带对齐；local profile 块 true 承载开发态） */
    @org.springframework.beans.factory.annotation.Value("${travel.cors.local-origins-enabled:false}")
    private boolean localOriginsEnabled;

    private String[] mergeOrigins() {
        String[] exact = allowedOrigins.split(",");
        if (!localOriginsEnabled) {
            return exact;
        }
        String[] all = new String[exact.length + 2];
        System.arraycopy(exact, 0, all, 0, exact.length);
        all[exact.length] = "http://localhost:*";
        all[exact.length + 1] = "http://127.0.0.1:*";
        return all;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        if (rateLimitEnabled) {
            registry.addInterceptor(rateLimitInterceptor)
                    .addPathPatterns("/api/**");
        }
        registry.addInterceptor(jwtAuthInterceptor)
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
                        "/api/v1/chat/turns/interrupt-beacon");
        // BY-4e：admin 面纵深第二层——注册序=执行序（JwtAuth 先注入身份，本拦截器后置
        // 校验 AdminAccessService.isAdmin，40302 拒绝；控制器逐方法校验保留=双校验幂等）
        registry.addInterceptor(adminAccessInterceptor)
                .addPathPatterns("/api/v1/admin/**");
    }
}
