package com.travel.crawl.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.crawl.config.CrawlProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * CW-B5（#43）：导入链启动期就绪探针（默认关闭，travel.crawl.import-chain-check.enabled=true 时装配）。
 * 启动后调用 knowledge 的 GET /api/v1/etl/import/readiness，configured=false 时 WARN。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "travel.crawl.import-chain-check", name = "enabled", havingValue = "true")
public class CrawlImportChainProbe implements ApplicationRunner {

    private final CrawlProperties props;
    private final ObjectMapper mapper;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).build();

    public CrawlImportChainProbe(CrawlProperties props, ObjectMapper mapper) {
        this.props = props;
        this.mapper = mapper;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            String url = props.getKnowledgeBaseUrl() + "/api/v1/etl/import/readiness";
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(10))
                    .GET();
            if (props.getInternalToken() != null && !props.getInternalToken().isBlank()) {
                builder.header("X-Internal-Token", props.getInternalToken());
            }
            HttpResponse<String> resp = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                log.warn("[CrawlImportProbe] 就绪探针非 200: http={}", resp.statusCode());
                return;
            }
            JsonNode data = mapper.readTree(resp.body()).path("data");
            boolean configured = data.path("configured").asBoolean(false);
            if (!configured) {
                log.warn("[CrawlImportProbe] 导入目录未配置：真实抓取文件将无法导入（且已不计死信）");
            }
        } catch (Exception e) {
            log.warn("[CrawlImportProbe] 就绪探针调用异常（忽略不阻断启动）: {}", e.getMessage());
        }
    }
}
