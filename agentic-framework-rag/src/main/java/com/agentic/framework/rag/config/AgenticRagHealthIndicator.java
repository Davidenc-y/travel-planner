package com.agentic.framework.rag.config;

import org.elasticsearch.client.RequestOptions;
import org.elasticsearch.client.RestHighLevelClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;

import java.io.IOException;

/**
 * 框架 RAG 健康指示器（BG-3）：ES 可达性简化探针 + Milvus 探测面披露。
 *
 * <p>修订约束（方案 BG-3）：简化健康检查面防 /actuator/health 响应劣化——ES 侧只做
 * HLRC ping（HEAD 集群探针，零文档读取）；Milvus 侧框架类路径无客户端依赖（访问滞留
 * knowledge 侧），本探针如实披露 not-probed 而非伪造可达性（E-75 零信任）。
 * 上下文无 RestHighLevelClient bean 时报 unknown（纯向量库/无 ES 消费者属合法形态）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public class AgenticRagHealthIndicator implements HealthIndicator {

    private final ObjectProvider<RestHighLevelClient> esClientProvider;

    public AgenticRagHealthIndicator(ObjectProvider<RestHighLevelClient> esClientProvider) {
        this.esClientProvider = esClientProvider;
    }

    @Override
    public Health health() {
        RestHighLevelClient client = esClientProvider.getIfAvailable();
        if (client == null) {
            return Health.unknown()
                    .withDetail("es", "no RestHighLevelClient bean in context")
                    .withDetail("milvus", "not-probed (no client in framework classpath)")
                    .build();
        }
        try {
            boolean reachable = client.ping(RequestOptions.DEFAULT);
            if (reachable) {
                return Health.up()
                        .withDetail("es", "ping-ok")
                        .withDetail("milvus", "not-probed (no client in framework classpath)")
                        .build();
            }
            return Health.down()
                    .withDetail("es", "ping-false")
                    .withDetail("milvus", "not-probed (no client in framework classpath)")
                    .build();
        } catch (IOException ex) {
            return Health.down(ex)
                    .withDetail("milvus", "not-probed (no client in framework classpath)")
                    .build();
        }
    }
}
