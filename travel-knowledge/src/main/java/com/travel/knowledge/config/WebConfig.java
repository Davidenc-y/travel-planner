package com.travel.knowledge.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import com.travel.common.web.guard.RateLimitInterceptor;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Web MVC 配置（F87）：允许 travel-frontend（Next.js :3000）跨域调用 knowledge API。
 *
 * <p>仅开放用户面端点（attractions）；ETL / rag / memory 为后端集成与测试专用，
 * 前端不得直接调用（CORS 白名单与业务语义双重约束）。</p>
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final RateLimitInterceptor rateLimitInterceptor;
    private final com.travel.knowledge.security.InternalTokenInterceptor internalTokenInterceptor;

    public WebConfig(RateLimitInterceptor rateLimitInterceptor,
                     com.travel.knowledge.security.InternalTokenInterceptor internalTokenInterceptor) {
        this.rateLimitInterceptor = rateLimitInterceptor;
        this.internalTokenInterceptor = internalTokenInterceptor;
    }

    // CS-E5：CORS 单源化（F87/F92 精确来源可配置+localhost:* 通配叠加面随迁
    // CorsMappingsHelper；三键 Environment 直读等价，行为逐字节保持）
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.core.env.Environment env;

    // Y-2b：旧限流拦截器退役开关（显式登记现状值=true=注册，缺省=true 字节等价）；
    // 置 false=退役注册点（Bean 保留不阻断启动），限流交 SENTINEL_ENABLED 主闸开启后的
    // starter 内建 Web 埋点——双轨三态语义见方案 §一 Y-2b
    @Value("${travel.rate-limit.enabled:true}")
    private boolean rateLimitEnabled;

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        // CS-E5：单源注册（knowledge=双 mapping 三方法）
        com.travel.common.config.CorsMappingsHelper.register(env, registry,
                "GET,POST,OPTIONS", "/api/v1/attractions/**", "/api/v1/files/**");
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // F90：仅用户面 attractions 端点限流；ETL/RAG/memory 为后端集成，不在此限流
        if (rateLimitEnabled) {
            registry.addInterceptor(rateLimitInterceptor)
                    .addPathPatterns("/api/v1/attractions/**");
        }
        // M21-3（SEC-02-04/05/07/08）：管理面端点服务间共享密钥（fail-closed）
        // CV-F6（op3，#77 全面内部化 2026-11-26 用户定案-4）：rag/attractions/files 全部
        // 纳入内部令牌拦截；回退键 travel.knowledge.public-read-enabled=true 时
        // attractions GET 恢复匿名=旧行为（拦截器面读键分流；LLM 触发面任何情况下
        // 都必须内部令牌——rag/search、attractions/search|stream 不在豁免面）
        // CV 审计修复（P1 安全）：structquery 与 meta 两组端点此前不在拦截面内——
        // /api/v1/structquery/query 可无内部令牌直接调用（CV-C8 端点注释声称"鉴权面=既有
        // InternalTokenInterceptor 组"但从未挂入该组；实弹 200 无令牌）。现并入同一拦截组。
        registry.addInterceptor(internalTokenInterceptor)
                .addPathPatterns("/api/v1/etl/**", "/api/v1/memory/**", "/api/v1/rag/**",
                        "/api/v1/files/**", "/api/v1/attractions/**",
                        "/api/v1/structquery/**", "/api/v1/meta/**");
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
