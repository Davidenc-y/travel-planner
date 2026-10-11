package com.agentic.framework.gateway.core;

import org.springframework.http.client.reactive.JdkClientHttpConnector;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;

/**
 * BJ-4③：gateway WebClient 构建共享点（原 ChatModelFactory/LegacyModelFallbackConfig
 * 双份 jdkClient+JdkClientHttpConnector 样板收敛；读超时面仍由调用方按需另配）。
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public final class GatewayWebClients {

    private GatewayWebClients() {
    }

    /** connectTimeout(seconds) 的 WebClient.Builder（行为与两处原私有方法逐字节等价）。 */
    public static WebClient.Builder webClientBuilder(long timeoutSeconds) {
        java.net.http.HttpClient jdkClient = java.net.http.HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(timeoutSeconds))
                .build();
        return WebClient.builder().clientConnector(new JdkClientHttpConnector(jdkClient));
    }
}
