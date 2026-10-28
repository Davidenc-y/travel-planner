package com.travel.crawl.config;

import com.agentic.framework.core.guard.CircuitBreaker;
import com.agentic.framework.core.guard.ExternalApiGuard;
import com.agentic.framework.core.guard.RequestThrottle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * CG-D3②：Wikidata 独立 ExternalApiGuard 装配（CF-B3 javadoc 预告位顺延落地——
 * 与 amap 双源守卫同构：quota 位=Wikidata 无月配额域恒放行、throttle/breaker=
 * wikidata/circuit 自有参数自持实例；AmapExternalApiGuardConfig 共享 throttle bean
 * 零触碰=零注入面歧义）。
 */
@Configuration
public class WikidataExternalApiGuardConfig {

    @Bean
    public ExternalApiGuard wikidataExternalApiGuard(CrawlProperties props) {
        CrawlProperties.Wikidata wd = props.getDetail().getWikidata();
        return new ExternalApiGuard(
                apiTag -> true,
                new RequestThrottle(wd.getMinIntervalMs(), 0, 0),
                new CircuitBreaker(props.getCircuit().getFailureThreshold(),
                        props.getCircuit().getWindowMs(),
                        props.getCircuit().getOpenTimeoutMs()),
                "wikidata-guard");
    }
}
