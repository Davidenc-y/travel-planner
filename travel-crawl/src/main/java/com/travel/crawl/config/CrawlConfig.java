package com.travel.crawl.config;

import com.travel.crawl.store.CrawlQueue;
import com.travel.crawl.store.LocalCrawlFileStore;
import com.travel.crawl.store.LocalCrawlQueue;
import com.agentic.framework.core.guard.MonthlyQuotaGuard;
import com.agentic.framework.core.guard.QuotaGuard;
import com.agentic.framework.core.guard.RequestThrottle;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 爬虫基础组件装配（F110-B）：节流器 + 配额守卫（接口）+ 本地执行队列 */
@Configuration
public class CrawlConfig {

    @Bean
    public RequestThrottle requestThrottle(CrawlProperties props) {
        return new RequestThrottle(props.getMinIntervalMs(),
                props.getJitterMinMs(), props.getJitterMaxMs());
    }

    @Bean
    @ConditionalOnProperty(name = "travel.crawl.quota-type", havingValue = "local",
            matchIfMissing = true)
    public QuotaGuard quotaGuard(CrawlProperties props) {
        return new MonthlyQuotaGuard(props.getMonthlyQuota(), props.getMonthlyWarnRatio());
    }

    @Bean
    @ConditionalOnProperty(name = "travel.crawl.queue-type", havingValue = "local",
            matchIfMissing = true)
    public CrawlQueue localCrawlQueue(LocalCrawlFileStore fileStore) {
        return new LocalCrawlQueue(fileStore);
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
