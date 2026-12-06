package com.travel.gateway.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.CorsWebFilter;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;

import java.util.List;

/**
 * AW-1：网关 CORS 配置——前端（localhost:3000）直连网关（8083）SSE/prewrite 为跨域，
 * 预检 OPTIONS 无 Authorization 头被 ReactiveJwtAuthFilter 401 拒绝（2026-10-03 实测：
 * 规划成功但锚定/偏好回写链全断）。本过滤器置最高优先级：预检直接应答、实际请求补
 * CORS 响应头；allowedOriginPatterns 限本机开发源，生产同源不受影响。
 */
@Configuration
public class GatewayCorsConfig {

    /** BW-10⑭：本机 origin 附加开关。CR-B3：缺省 true→false（与 knowledge WebConfig 对齐——
     *  缺省暴露 localhost origin=开发便利外泄到生产面）；local profile 已显式 true（yml :112）=
     *  dev 不受影响；回滚=缺省回 true 或显式配置。 */
    @org.springframework.beans.factory.annotation.Value("${travel.cors.local-origins-enabled:false}")
    private boolean localOriginsEnabled;

    /** CT-D2：生产 CORS 白名单（默认空=保持现状全拒 fail-safe 方向；与 servlet 侧
     *  CorsMappingsHelper 同键同形 String+split〔E-168 合规形态〕；逗号分隔，env 注入样例
     *  ${TRAVEL_CORS_ORIGINS:} 见 gateway application.yml 注释键样）。 */
    @org.springframework.beans.factory.annotation.Value("${travel.cors.allowed-origins:}")
    private String allowedOrigins;

    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    public CorsWebFilter gatewayCorsWebFilter() {
        CorsConfiguration config = buildConfiguration();
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return new CorsWebFilter(source);
    }

    /** CT-D2：配置组装抽出=包级可测面（白名单/本机开关/credentials 三面单测直验）。 */
    CorsConfiguration buildConfiguration() {
        CorsConfiguration config = new CorsConfiguration();
        if (localOriginsEnabled) {
            config.setAllowedOriginPatterns(List.of("http://localhost:*", "http://127.0.0.1:*"));
        }
        if (allowedOrigins != null && !allowedOrigins.isBlank()) {
            config.setAllowedOrigins(java.util.Arrays.stream(allowedOrigins.split(","))
                    .map(String::trim).filter(s -> !s.isEmpty()).toList());
        }
        config.addAllowedMethod("*");
        config.addAllowedHeader("*");
        config.setAllowCredentials(true);
        config.setMaxAge(3600L);
        return config;
    }

    /** CX-A5（S-6）：网关安全响应头（WebFilter，@Order(-200) 最低序先于业务面）。 */
    @org.springframework.context.annotation.Bean
    public com.travel.gateway.security.SecurityHeadersWebFilter securityHeadersWebFilter(
            @org.springframework.beans.factory.annotation.Value("${travel.security.headers-enabled:true}") boolean headersEnabled,
            @org.springframework.beans.factory.annotation.Value("${travel.security.hsts-enabled:false}") boolean hstsEnabled) {
        return new com.travel.gateway.security.SecurityHeadersWebFilter(headersEnabled, hstsEnabled);
    }
}
