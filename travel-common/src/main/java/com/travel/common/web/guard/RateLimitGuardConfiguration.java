package com.travel.common.web.guard;

import com.agentic.framework.core.guard.RateLimiter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * CV-H6③：限流装配单源（原 knowledge/planning 两份 GuardConfig 逐字同体收敛——
 * 双宿主 CommonMarker 扫描面自动承载；@ConditionalOnMissingBean=宿主自定义让位）。
 *
 * <p>F90/F91 语义保持：RateLimiter（travel.rate-limit.per-minute 缺省 100）+
 * RateLimitInterceptor（MVC 注册面归各宿主 WebConfig）。</p>
 */
@Configuration
public class RateLimitGuardConfiguration {

    @Value("${travel.rate-limit.per-minute:100}")
    private int perMinute;

    @Bean
    @ConditionalOnMissingBean
    public RateLimiter rateLimiter() {
        return new RateLimiter(perMinute);
    }

    @Bean
    @ConditionalOnMissingBean
    public RateLimitInterceptor rateLimitInterceptor(RateLimiter rateLimiter) {
        return new RateLimitInterceptor(rateLimiter);
    }
}
