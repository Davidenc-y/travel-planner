package com.travel.domain.config;

import com.agentic.framework.workflow.cancellation.CancellationListenerObserver;
import com.travel.common.event.EventConsumerRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * åæ¶è§æµ SPI ä¸å¡æ¡¥æ¥ï¼BK-6c/R14ï¼å§æ EventConsumerRegistry ä¿è§æµé¢ï¼å£°æå³è®© fw no-op ç¼ºçè®©ä½ï¼ã
 */
@Configuration
public class CancellationObserverBridgeConfiguration {

    @Bean
    public CancellationListenerObserver cancellationListenerObserver(EventConsumerRegistry registry) {
        return new CancellationListenerObserver() {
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
