package com.agentic.framework.rag.config;

import com.agentic.framework.core.exec.HealthProbe;
import org.elasticsearch.client.RequestOptions;
import org.elasticsearch.client.RestHighLevelClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;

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

    private static final String MILVUS_NOT_PROBED = "not-probed (no client in framework classpath)";
    private static final String MILVUS_DETAIL_KEY = "milvus";

    private final ObjectProvider<RestHighLevelClient> esClientProvider;
    private final long probeTimeoutMs;

    public AgenticRagHealthIndicator(ObjectProvider<RestHighLevelClient> esClientProvider, long probeTimeoutMs) {
        this.esClientProvider = esClientProvider;
        this.probeTimeoutMs = probeTimeoutMs;
    }

    @Override
    public Health health() {
        RestHighLevelClient client = esClientProvider.getIfAvailable();
        if (client == null) {
            return Health.unknown()
                    .withDetail("es", "no RestHighLevelClient bean in context")
                    .withDetail(MILVUS_DETAIL_KEY, MILVUS_NOT_PROBED)
                    .build();
        }
        // CX-H5：真探针限时——ES 不可达时 ping 会阻塞到连接超时，拖垮 /actuator/health 的响应
        Health probe = HealthProbe.withTimeout(() -> ping(client), probeTimeoutMs, "es");
        // 超时/中断结果由包络生成、无异常对象：补 Milvus 探测面披露；其余结果已在探针内带全明细与异常，原样透出
        return probe.getDetails().containsKey(MILVUS_DETAIL_KEY) ? probe
                : new Health.Builder(probe.getStatus(), probe.getDetails())
                        .withDetail(MILVUS_DETAIL_KEY, MILVUS_NOT_PROBED)
                        .build();
    }

    /** 探针内建全明细与异常（异常对象在包外不可读，事后补明细会丢异常——故明细在探针内一次建全）。 */
    private Health ping(RestHighLevelClient client) {
        try {
            boolean reachable = client.ping(RequestOptions.DEFAULT);
            return (reachable ? Health.up().withDetail("es", "ping-ok")
                    : Health.down().withDetail("es", "ping-false"))
                    .withDetail(MILVUS_DETAIL_KEY, MILVUS_NOT_PROBED)
                    .build();
        } catch (Exception ex) {
            return Health.down(ex)
                    .withDetail(MILVUS_DETAIL_KEY, MILVUS_NOT_PROBED)
                    .build();
        }
    }
}
