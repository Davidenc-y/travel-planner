package com.travel.knowledge.rerank;

import com.fasterxml.jackson.databind.JsonNode;
import com.travel.knowledge.rag.config.TravelConfigKeys;
import com.travel.common.util.JsonUtils;
import com.travel.knowledge.rag.model.SearchResult;
import com.agentic.framework.rag.support.metrics.RagRoutingMetrics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import com.agentic.framework.core.exec.AgenticExecutors;
import com.agentic.framework.async.runner.LlmCallRunner;
import com.agentic.framework.core.observe.DegradationRecorder;

/**
 * M4-6：DashScope 精排 Reranker（type=dashscope 时生效，默认不生效）。
 *
 * <p>POST {@code /api/v1/services/rerank/text-rerank/text-rerank}（Bearer
 * {@code spring.ai.dashscope.api-key}，model=qwen3.7-text-rerank（BX-4d 换装，端点/参数同官方 rerank 域），return_documents=false），
 * 读响应 {@code output.results[].index} 映射回原候选列表。设计要点：</p>
 * <ul>
 *   <li>M8-9d：<b>只重排、不截断</b>（top_n=候选池大小），最终 topK 由模板出口统一截断；</li>
 *   <li><b>fail-open</b>：HTTP/超时/限频/解析任何失败按原顺序返回完整候选池 + WARN +
 *       fallback 计数（不做熔断，保持简单）；</li>
 *   <li>2s 硬性超时（{@link CompletableFuture#orTimeout}，虚拟线程）；</li>
 *   <li>{@code Semaphore(2)} 限频（tryAcquire 带超时等待，防并发穿透）；</li>
 *   <li>文档文本 = title + snippet；HTTP 交换点 {@link #exchange(String)} 可覆写（单测替身）。</li>
 * </ul>
 */
@Slf4j
@Component
@ConditionalOnProperty(name = TravelConfigKeys.RAG_RERANK_TYPE, havingValue = "dashscope")
public class DashScopeReranker implements Reranker {

    /** 精排专用虚拟线程池（orTimeout 超时后底层调用可被丢弃） */
    private static final ExecutorService RERANK_EXECUTOR = AgenticExecutors.createVirtual("knowledge-dashscopererank-rerank");

    /** 全局并发限频（DashScope rerank 并发上限 2） */
    private static final Semaphore CONCURRENCY = new Semaphore(2);

    private final RerankProperties properties;
    private final RagRoutingMetrics metrics;
    private final String apiKey;
    private final RestClient restClient;

    /** CK-E5：端点/模型经 RerankProperties 单源（travel.rag.rerank.endpoint/model；默认=原硬编码值）。 */
    public DashScopeReranker(RerankProperties properties,
                             RagRoutingMetrics metrics,
                             @Value("${spring.ai.dashscope.api-key:}") String apiKey) {
        this.properties = properties;
        this.metrics = metrics;
        this.apiKey = apiKey;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout((int) properties.getTimeoutMs());
        factory.setReadTimeout((int) properties.getTimeoutMs());
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    @Override
    public List<SearchResult> rerank(String query, List<SearchResult> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        try {
            if (!CONCURRENCY.tryAcquire(properties.getTimeoutMs(), TimeUnit.MILLISECONDS)) {
                return failOpen(candidates, "并发限频等待超时");
            }
            try {
                return LlmCallRunner.supplyWithTimeout("knowledge-dashscopererank-rerank", RERANK_EXECUTOR,
                        properties.getTimeoutMs(), TimeUnit.MILLISECONDS, () -> doRerank(query, candidates))
                        .join();
            } finally {
                CONCURRENCY.release();
            }
        } catch (Exception e) {
            return failOpen(candidates, e.getMessage());
        }
    }

    private List<SearchResult> doRerank(String query, List<SearchResult> candidates) {
        List<String> documents = candidates.stream()
                .map(r -> (safe(r.getTitle()) + "\n" + safe(r.getSnippet())).strip())
                .toList();
        Map<String, Object> body = Map.of(
                "model", properties.getModel(),
                "input", Map.of("query", query == null ? "" : query, "documents", documents),
                "parameters", Map.of("return_documents", false, "top_n", documents.size()));
        String response = exchange(JsonUtils.toJson(body));
        JsonNode results = parseResults(response);
        List<SearchResult> out = new ArrayList<>(results.size());
        for (JsonNode r : results) {
            int idx = r.path("index").asInt(-1);
            if (idx >= 0 && idx < candidates.size()) {
                SearchResult picked = candidates.get(idx);
                // CV-E1：回填 relevance_score（瞬态排序字段；缺省/负值=不覆盖 null）
                double rel = r.path("relevance_score").asDouble(-1);
                if (rel >= 0) {
                    picked.setRerankScore(rel);
                }
                out.add(picked);
            }
        }
        // M8-9d：只重排不截断（API 已按 top_n=池大小返回全部排序结果）
        return out;
    }

    private static JsonNode parseResults(String response) {
        try {
            JsonNode results = JsonUtils.getMapper().readTree(response).path("output").path("results");
            if (!results.isArray()) {
                throw new IllegalStateException("rerank 响应缺少 output.results: " + response);
            }
            return results;
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("rerank 响应解析失败: " + e.getMessage(), e);
        }
    }

    /** HTTP 交换点（protected 便于单测覆写替身，不起真实网络） */
    protected String exchange(String jsonBody) {
        return restClient.post()
                .uri(properties.getEndpoint())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(jsonBody)
                .retrieve()
                .body(String.class);
    }

    /** fail-open：原顺序返回完整候选池 + WARN + fallback 计数 */
    private List<SearchResult> failOpen(List<SearchResult> candidates, String reason) {
        metrics.recordRerankFallback();
        DegradationRecorder.shared().record("rerank_fail_open");
        log.warn("[DashScopeReranker] rerank 失败，fail-open 原顺序返回候选池({} 条): {}",
                candidates.size(), reason);
        return candidates;
    }

    private static String safe(String v) {
        return v == null ? "" : v;
    }
}
