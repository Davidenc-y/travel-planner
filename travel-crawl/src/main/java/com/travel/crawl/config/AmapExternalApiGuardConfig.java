package com.travel.crawl.config;

import com.agentic.framework.core.guard.CircuitBreaker;
import com.agentic.framework.core.guard.ExternalApiGuard;
import com.agentic.framework.core.guard.QuotaGuard;
import com.agentic.framework.core.guard.RequestThrottle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * CF-B3：amap 双源（text/around）共用 ExternalApiGuard 装配（同配额域=同 quota/throttle/
 * breaker 实例）。quota=现有 {@link QuotaGuard} 适配框架端口形态（apiTag 单键实现忽略）；
 * throttle=共享 bean（CrawlConfig 既有）；breaker=circuit 三参数（around 补齐熔断面）。
 *
 * <p>附件 A §6：组合顺序 quota→throttle→breaker 与旧 Text 直组逐字同构；配额拒绝不进
 * 组合器——两源 fetch 保留 tryAcquire 预检 ISE 止轮语义（配额耗尽=全局止轮非单次跳过，
 * 组合器 empty 判定不适用配额面）；Wikidata 独立实例顺延 CF 后。</p>
 */
@Configuration
public class AmapExternalApiGuardConfig {

    @Bean
    public ExternalApiGuard amapExternalApiGuard(QuotaGuard quotaGuard, RequestThrottle throttle,
            CrawlProperties props) {
        return new ExternalApiGuard(
                apiTag -> quotaGuard.tryAcquire(),
                throttle,
                new CircuitBreaker(props.getCircuit().getFailureThreshold(),
                        props.getCircuit().getWindowMs(),
                        props.getCircuit().getOpenTimeoutMs()),
                "amap-guard");
    }
}
