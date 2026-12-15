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
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;

/**
 * CW-B5（#43）+CY-D1：导入链就绪探针（travel.crawl.import-chain-check.enabled=true 时装配，committed 已置 true）。
 * 启动后与每次定时轮次前调用 knowledge 的 GET /api/v1/etl/import/readiness
 * （附 candidateDir=自身 fileDir 绝对路径），把结果归成三态：
 * <ul>
 *   <li>{@link ChainState#READY}——知识服务答复“爬虫文件目录在导入白名单之下”；</li>
 *   <li>{@link ChainState#BROKEN}——知识服务明确答复链路不通（导入目录未配置 / 不在白名单下）；
 *       只有这一态拦定时抓取（抓了也没人能导入）；</li>
 *   <li>{@link ChainState#UNKNOWN}——探针没问出结果（知识服务不可达 / 非 200 / 令牌不符 / 超时 / 响应解析失败）。
 *       <b>不拦抓取</b>：抓取本来就不依赖知识服务是否在线，产物留在磁盘等对方恢复后由变更扫描导入。</li>
 * </ul>
 * 审计修复（CY-AUDIT-12，2026-12-13）：原实现只有“就绪/未就绪”两态且探针没问出结果也算未就绪——
 * 知识服务没起或内部令牌配错时定时抓取会整轮跳过。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "travel.crawl.import-chain-check", name = "enabled", havingValue = "true")
public class CrawlImportChainProbe implements ApplicationRunner {

    /** 导入链三态（见类注释）。 */
    public enum ChainState { READY, BROKEN, UNKNOWN }

    private final CrawlProperties props;
    private final ObjectMapper mapper;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).build();
    /** 最近一次探测的结论（缺省 UNKNOWN=还没探过）。 */
    private volatile ChainState state = ChainState.UNKNOWN;
    private volatile String detail = "not probed yet";
    private volatile long lastCheckedAtMillis;

    public CrawlImportChainProbe(CrawlProperties props, ObjectMapper mapper) {
        this.props = props;
        this.mapper = mapper;
    }

    /**
     * 定时轮次守卫入口：先重新探测，只有知识服务明确答复链路不通才返回 false。
     * 探针没问出结果不拦（见类注释）。
     */
    public boolean isChainReady() {
        return refresh() != ChainState.BROKEN;
    }

    /** 最近一次探测的结论（只读缓存态，不外呼——健康指示器用）。 */
    public ChainState currentState() {
        return state;
    }

    /** 最近一次探测的说明（不含路径回显）。 */
    public String currentDetail() {
        return detail;
    }

    /** 最近一次探测的时间（epoch 毫秒；0=还没探过）。 */
    public long lastCheckedAtMillis() {
        return lastCheckedAtMillis;
    }

    @Override
    public void run(ApplicationArguments args) {
        refresh();
    }

    /** 向知识服务探一次并更新缓存态；返回本次结论。外呼失败一律归 UNKNOWN，不抛出、不阻断调用方。 */
    public synchronized ChainState refresh() {
        String configuredDir = props.getFileDir();
        String candidate = (configuredDir == null || configuredDir.isBlank())
                ? "" : Path.of(configuredDir).toAbsolutePath().normalize().toString();
        try {
            String url = props.getKnowledgeBaseUrl() + "/api/v1/etl/import/readiness?candidateDir="
                    + URLEncoder.encode(candidate, StandardCharsets.UTF_8);
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(10))
                    .GET();
            if (props.getInternalToken() != null && !props.getInternalToken().isBlank()) {
                builder.header("X-Internal-Token", props.getInternalToken());
            }
            HttpResponse<String> resp = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                log.warn("[CrawlImportProbe] 就绪探针非 200（抓取照常，产物待知识服务恢复后导入）: http={}",
                        resp.statusCode());
                return conclude(ChainState.UNKNOWN, "knowledge readiness http " + resp.statusCode());
            }
            JsonNode data = mapper.readTree(resp.body()).path("data");
            if (!data.isContainerNode()) {
                log.warn("[CrawlImportProbe] 就绪探针响应无法解析（抓取照常）");
                return conclude(ChainState.UNKNOWN, "knowledge readiness body unparsable");
            }
            if (!data.path("configured").asBoolean(false)) {
                log.error("[CrawlImportProbe] 知识服务未配置导入目录：抓取文件无法导入，跳过定时抓取");
                return conclude(ChainState.BROKEN, "knowledge import base dir not configured");
            }
            if (!data.path("inBase").asBoolean(false)) {
                log.error("[CrawlImportProbe] 爬虫文件目录不在 knowledge 导入白名单之下：两端设置同一个 ETL_IMPORT_BASE_DIR");
                return conclude(ChainState.BROKEN, "fileDir not under knowledge import base");
            }
            return conclude(ChainState.READY, "ready");
        } catch (Exception e) {
            log.warn("[CrawlImportProbe] 就绪探针没问出结果（抓取照常，产物待知识服务恢复后导入）: {}",
                    e.getClass().getSimpleName());
            return conclude(ChainState.UNKNOWN, "knowledge unreachable: " + e.getClass().getSimpleName());
        }
    }

    private ChainState conclude(ChainState next, String nextDetail) {
        state = next;
        detail = nextDetail;
        lastCheckedAtMillis = System.currentTimeMillis();
        return next;
    }
}
