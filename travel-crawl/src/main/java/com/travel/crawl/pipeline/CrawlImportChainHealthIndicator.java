package com.travel.crawl.pipeline;

import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * CY-D3 op a3：导入链健康指示器——按探针的缓存态上报：{@link CrawlImportChainProbe.ChainState#BROKEN}
 * （知识服务明确答复文件目录不在导入白名单下）→ DOWN 携 importChain 明细；READY → UP；
 * UNKNOWN（探针没问出结果）→ UNKNOWN（不拉低整体健康）。
 * 与探针同条件装配（enabled=true）：探针关闭=指示器缺席，health 面不因此 DOWN。
 *
 * <p>审计修复（CY-AUDIT-12，2026-12-13）：只读缓存态，不在健康检查里外呼——原先每次健康检查都同步
 * 请求知识服务一次（连接 5s + 读 10s，且探测方法是 synchronized），对方不可达时健康端点被拖住、
 * 并发检查串行化。</p>
 */
@Component
@ConditionalOnProperty(prefix = "travel.crawl.import-chain-check", name = "enabled", havingValue = "true")
public class CrawlImportChainHealthIndicator implements HealthIndicator {

    private final CrawlImportChainProbe probe;

    public CrawlImportChainHealthIndicator(CrawlImportChainProbe probe) {
        this.probe = probe;
    }

    @Override
    public Health health() {
        CrawlImportChainProbe.ChainState state = probe.currentState();
        Health.Builder builder = switch (state) {
            case READY -> Health.up();
            case BROKEN -> Health.down();
            case UNKNOWN -> Health.unknown();
        };
        return builder
                .withDetail("importChain", probe.currentDetail())
                .withDetail("probedAt", probe.lastCheckedAtMillis())
                .build();
    }
}
