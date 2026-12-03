package com.travel.crawl.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.crawl.config.CrawlProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;

/** 本地直连：调用 knowledge 导入接口（upsert）完成导入+向量化。
 *  CJ-C4/E-141：无条件装配——pipeline-mq-enabled 键族假面清偿（true 分支零实现的历史假面；Phase 2 MQ Publisher 接口位保留）。 */
@Slf4j
@Component
public class LocalPipelinePublisher implements PipelinePublisher {

    private final CrawlProperties props;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15)).build();
    private final ObjectMapper mapper;

    public LocalPipelinePublisher(ObjectMapper mapper, CrawlProperties props) {
        this.mapper = mapper;
        this.props = props;
    }

    @Override
    public PipelineResult publish(Path file) {
        try {
            String filePath = URLEncoder.encode(file.toAbsolutePath().toString(), StandardCharsets.UTF_8);
            String url = props.getKnowledgeBaseUrl() + "/api/v1/etl/import?filePath=" + filePath
                    + "&mode=" + (props.getImportCfg().isUpdateExisting() ? "upsert" : "insert");
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(300))
                    .POST(HttpRequest.BodyPublishers.noBody());
            // M21-3（SEC-02-04）：管理面端点共享密钥（knowledge 侧 fail-closed 校验）
            if (props.getInternalToken() != null && !props.getInternalToken().isBlank()) {
                builder.header("X-Internal-Token", props.getInternalToken());
            }
            HttpRequest req = builder.build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            JsonNode json = mapper.readTree(resp.body());
            int code = json.path("code").asInt(-1);
            boolean ok = resp.statusCode() == 200 && code == 200;
            FailureKind kind = ok ? FailureKind.NONE : classifyFailure(resp.statusCode(), code);
            int inserted = json.path("data").asInt(0);
            int updated = 0;
            int skipped = 0;
            int failed = 0;
            String statsHeader = resp.headers().firstValue("X-Import-Stats").orElse(null);
            if (statsHeader != null && !statsHeader.isBlank()) {
                JsonNode stats = mapper.readTree(statsHeader);
                inserted = stats.path("inserted").asInt(inserted);
                updated = stats.path("updated").asInt(0);
                skipped = stats.path("skipped").asInt(0);
                failed = stats.path("failed").asInt(0); // BW-4c②：缺键=旧响应向后兼容（getOrDefault 语义）
            }
            log.info("[Pipeline] 导入结果: file={}, http={}, code={}, kind={}, inserted={}, updated={}, skipped={}, failed={}",
                    file.getFileName(), resp.statusCode(), code, kind,
                    inserted, updated, skipped, failed);
            return new PipelineResult(ok, inserted, updated, skipped, failed, kind);
        } catch (Exception e) {
            log.warn("[Pipeline] 导入失败（文件保留 0 前缀待重试）: file={}, error={}",
                    file.getFileName(), e.getMessage());
            return new PipelineResult(false, 0, 0, 0, 0, FailureKind.TRANSIENT);
        }
    }

    /** CW-B5：按响应 code/http 分类导入失败原因。 */
    static FailureKind classifyFailure(int httpStatus, int code) {
        if (code == 40011 || code == 40012 || code == 40013) {
            return FailureKind.CONFIG_CLOSED;
        }
        if (code == 40101 || code == 40105 || (code >= 40300 && code <= 40399)
                || httpStatus == 401 || httpStatus == 403) {
            return FailureKind.UNAUTHORIZED;
        }
        return FailureKind.TRANSIENT;
    }
}
