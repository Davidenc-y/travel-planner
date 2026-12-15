package com.travel.crawl.source;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.common.util.CityNames;
import com.travel.crawl.config.CrawlProperties;
import com.travel.crawl.model.AttractionRaw;
import com.agentic.framework.core.guard.ExternalApiGuard;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 高德周边搜索源（F110-B 备胎）：location+radius，规避文本搜索中文关键词问题；
 * 默认关闭（travel.crawl.sources.around-enabled=true 时启用），城市中心坐标来自
 * travel.crawl.sources.city-centers 配置。
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "travel.crawl.sources.around-enabled", havingValue = "true")
public class AmapAroundSource implements CrawlSource {

    private final CrawlProperties props;
    private final ExternalApiGuard apiGuard;
    private final HttpClient httpClient;
    private final ObjectMapper mapper;
    /** CX-F1 op4：主源 type 派生器（可选注入——text 源禁用时降级 fallbackType 字面量） */
    private final AmapTextSource typeDeriver;
    private boolean deriverWarned;

    public AmapAroundSource(ObjectMapper mapper, CrawlProperties props,
            @org.springframework.beans.factory.annotation.Qualifier("amapExternalApiGuard") ExternalApiGuard apiGuard,
            org.springframework.beans.factory.ObjectProvider<AmapTextSource> textSource) {
        this.mapper = mapper;
        this.props = props;
        this.apiGuard = apiGuard;
        this.typeDeriver = textSource.getIfAvailable();
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    }

    @Override
    public String name() {
        return "amap-around";
    }

    @Override
    public boolean enabled() {
        return props.isEnabled() && props.getAmap().getWebApiKey() != null
                && !props.getAmap().getWebApiKey().isBlank();
    }

    @Override
    public List<AttractionRaw> fetch(CrawlQuery query, int pageNum) {
        String location = query.location();
        if (location == null && query.city() != null) {
            location = props.getSources().cityCenterMap().get(query.city());
        }
        if (location == null || location.isBlank()) {
            return List.of();
        }
        // B6b：配额耗尽=guard QUOTA 拒绝→止轮（单点计量）；熔断/探针/异常=单次跳过
        final String loc = location;
        com.agentic.framework.core.guard.ExternalApiGuard.Outcome<java.util.List<com.travel.crawl.model.AttractionRaw>> o =
                apiGuard.executeWithReason(name(), () -> Optional.of(doFetch(loc, pageNum, query)));
        if (o.reject() == com.agentic.framework.core.guard.ExternalApiGuard.Reject.QUOTA) {
            throw new com.travel.crawl.exception.CrawlQuotaExhaustedException("月度配额已用完，停止抓取");
        }
        return o.value().orElse(List.of());
    }

    /** 组装 v5 place/around 请求 URL（包可见=单测断言官方参数；CL-B2 与 Text 源 buildUrl 形态对齐） */
    String buildUrl(String location, int pageNum) {
        return props.getAmap().getAroundBaseUrl()
                + "?key=" + props.getAmap().getWebApiKey()
                + "&location=" + location
                + "&radius=" + props.getAmap().getAroundRadius()
                + "&types=" + props.getAmap().getTypes()
                + "&page_num=" + pageNum
                + "&page_size=25"
                + "&show_fields=photos,business";
    }

    private List<AttractionRaw> doFetch(String location, int pageNum, CrawlQuery query) {
        try {
            String url = buildUrl(location, pageNum);
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(30))
                    .header("User-Agent", "travel-planner-crawler/1.0")
                    .GET().build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                return List.of();
            }
            JsonNode root = mapper.readTree(resp.body());
            if (root == null || !"1".equals(root.path("status").asText())) {
                return List.of();
            }
            return parsePois(root, query.city());
        } catch (InterruptedException e) {
            // 中断面等价旧内吞（非服务故障，不计熔断）
            Thread.currentThread().interrupt();
            return List.of();
        } catch (java.io.IOException e) {
            // IO 面转非受检传播组合器=recordFailure（熔断三键新面）；返回面经 orElse 仍 List.of()
            throw new com.travel.crawl.exception.CrawlFetchIoException("amap-around fetch io: " + e.getMessage(), e);
        }
    }

    /** 解析 POI JSON（包可见=单测直验；CL-B2 补 business 组映射=AmapTextSource:221 同款） */
    List<AttractionRaw> parsePois(JsonNode root, String fallbackCity) {
        List<AttractionRaw> items = new ArrayList<>();
        for (JsonNode poi : root.path("pois")) {
            String name = poi.path("name").asText("");
            if (name.isBlank()) {
                continue;
            }
            String city = poi.path("cityname").asText("");
            if (city.isBlank() || "[]".equals(city)) {
                city = fallbackCity;
            } else {
                city = CityNames.normalize(city);
            }
            String location = poi.path("location").asText("");
            Double lat = null;
            Double lng = null;
            if (location != null && location.contains(",")) {
                String[] ll = location.split(",");
                try {
                    lng = Double.parseDouble(ll[0].trim());
                    lat = Double.parseDouble(ll[1].trim());
                } catch (NumberFormatException ignored) {
                }
            }
            // CL-B2：show_fields business 组（opentime_week 优先/opentime_today 兜底 →
            // openHours 原文透传；rating 字符串形态容错=复用 Text 源 parseRating 单源）
            JsonNode biz = poi.path("business");
            String openHours = biz.path("opentime_week").asText("");
            if (openHours.isBlank()) {
                openHours = biz.path("opentime_today").asText("");
            }
            // CX-F1 op4：type/tags 与主源同口径（deriveType/deriveTags 单源；text 源
            // 缺位时降级 fallbackType/空 tags 并 WARN 一次）
            String poiType = poi.path("type").asText("");
            String type = typeDeriver != null
                    ? typeDeriver.deriveType(poiType)
                    : fallbackTypeOnce();
            // CY-D2 op b3：deriveTags 首参=typecode（前缀表按键 startsWith 查表）——传 POI 原生
            // typecode，不再传派生类型名（原传 type 恒匹配不到前缀表=tags 恒空面）
            String tags = typeDeriver != null
                    ? typeDeriver.deriveTags(poi.path("typecode").asText(""), poiType)
                    : "[\"景点\"]";
            items.add(new AttractionRaw(
                    poi.path("id").asText(null),
                    name, city, poi.path("adname").asText(""),
                    type, "", lat, lng, poi.path("address").asText(""),
                    openHours, null, null, AmapTextSource.parseRating(biz.path("rating").asText("")),
                    null, tags, "",
                    "", "amap"));
        }
        return items;
    }

    /** CX-F1 op4：typeDeriver 缺位时的降级类型（WARN 一次防日志刷屏） */
    private String fallbackTypeOnce() {
        if (!deriverWarned) {
            deriverWarned = true;
            log.warn("[Crawl] around 源缺主源派生器（text 源未启用），type 降级 fallbackType 字面量");
        }
        // CY-E3 op a2：兜底字面量退役——缺配即显性失败（词表/枚举单源纪律）
        String fb = props.getAmap().getFallbackType();
        if (fb == null || fb.isBlank()) {
            throw new IllegalStateException("travel.crawl.amap.fallback-type 未配置");
        }
        return fb;
    }
}
