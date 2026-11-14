package com.travel.domain.config;

import com.agentic.framework.stream.cancellation.CancellationObservabilityPort;
import com.agentic.framework.etl.event.EventConsumerRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 取消观测 SPI 业务桥接（BK-6c/R14：委托 EventConsumerRegistry 保观测面；声明即让 fw no-op 缺省让位）。
 */
@Configuration
public class CancellationObserverBridgeConfiguration {

    @Bean
    public CancellationObservabilityPort cancellationListenerObserver(EventConsumerRegistry registry) {
        return new CancellationObservabilityPort() {
            @Override
            public void register(String group, String name, String enabledKey, Runnable start, Runnable stop) {
                registry.register(group, name, enabledKey, start, stop);
            }

            @Override
            public void recordConsumed(String consumerKey) {
                registry.recordConsumed(consumerKey);
            }

            @Override
            public void recordRejected(String consumerKey) {
                registry.recordRejected(consumerKey);
            }
        };
    }
}
