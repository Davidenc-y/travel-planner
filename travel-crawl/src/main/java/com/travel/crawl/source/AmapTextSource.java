package com.travel.crawl.source;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.common.data.SourceConfidence;
import com.agentic.framework.core.guard.ExternalApiGuard;
import com.travel.common.util.CityNames;
import com.travel.crawl.config.CrawlProperties;
import com.travel.crawl.model.AttractionRaw;
import com.agentic.framework.core.guard.QuotaGuard;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 高德文本搜索源（F110-B，由 AmapClient 重构为 SPI 实现）：
 * adcode 优先（规避中文关键词静默空）、错误码退避重试、城市名空结果自动 adcode 重试、
 * tags 推导、图片 https 规范化、poiId 保留、熔断保护。
 */
@Slf4j
@Component
public class AmapTextSource implements CrawlSource {

    private static final Set<String> IMAGE_HOST_ALLOWED = Set.of(
            "amap.com", "autonavi.com", "restapi.amap.com", "store.is.autonavi.com");

    private final CrawlProperties props;
    private final ExternalApiGuard apiGuard;
    private final HttpClient httpClient;
    private final ObjectMapper mapper;
    /** CF-B4：致命 info 线程局部旗标（组合器 empty 吞异常为既有语义——致命面经此透出后
     * 由 fetch 上抛止轮；线程局部=并发城市抓取下无共享态竞争） */
    private final ThreadLocal<String> fatalResponseInfo = new ThreadLocal<>();
    /** CY-D2 op2：页失败原因穿透组合器（guard Outcome 无 cause 字段——照 CF-B4 fatalResponseInfo 同款） */
    private final ThreadLocal<String> pageFailInfo = new ThreadLocal<>();

    public AmapTextSource(ObjectMapper mapper, CrawlProperties props,
            @org.springframework.beans.factory.annotation.Qualifier("amapExternalApiGuard") ExternalApiGuard apiGuard) {
        this.mapper = mapper;
        this.props = props;
        this.apiGuard = apiGuard;
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    }

    @Override
    public String name() {
        return "amap-text";
    }

    @Override
    public boolean enabled() {
        return props.isEnabled() && props.getAmap().getWebApiKey() != null
                && !props.getAmap().getWebApiKey().isBlank();
    }

    @Override
    public List<AttractionRaw> fetch(CrawlQuery query, int pageNum) {
        // CF-B3：tryAcquire 预检 ISE 止轮语义保留（组合器 empty 判定不适用配额面——配额
        // 耗尽=全局止轮非单次跳过）；throttle→breaker→调用经共享组合器，顺序与旧直组逐字
        // 同构（附件 A §6），重试留 action 内=一次熔断计一面。
        // CV-B6（op2 配额单点计量）——执行面披露：ExternalApiGuard.execute 内
        // quota.tryAcquire 为唯一计量点；耗尽=guard 返回 empty（无致命 info）→
        // B6b：配额耗尽=QUOTA 拒绝→CrawlQuotaExhaustedException 止轮（CF-B3 契约）；熔断/探针/异常=单次跳过
        fatalResponseInfo.remove();
        pageFailInfo.remove();
        com.agentic.framework.core.guard.ExternalApiGuard.Outcome<java.util.List<com.travel.crawl.model.AttractionRaw>> o =
                apiGuard.executeWithReason(name(), () -> Optional.of(doFetch(query, pageNum)));
        if (o.reject() == com.agentic.framework.core.guard.ExternalApiGuard.Reject.QUOTA) {
            throw new com.travel.crawl.exception.CrawlQuotaExhaustedException("月度配额已用完，停止抓取");
        }
        // CY-D2 op2：失败不是空页——value 为空=熔断/限流/动作失败短路，显性上抛（调用方不得
        // 当"该城自然完成"推进游标）；动作失败的原因经 pageFailInfo 穿透组合器（Outcome 无 cause）
        List<AttractionRaw> out = o.value().orElseThrow(() -> {
            String pageFail = pageFailInfo.get();
            pageFailInfo.remove();
            return new com.travel.crawl.exception.CrawlPageFetchFailedException(
                    pageFail != null ? pageFail : "guard rejected: " + o.reject());
        });
        // CF-B4：致命 info（配额/密钥类白名单）穿透组合器后上抛止轮——旧无差别退避重试烧配额 retired
        String fatal = fatalResponseInfo.get();
        fatalResponseInfo.remove();
        if (fatal != null) {
            throw new com.travel.crawl.exception.AmapFatalResponseException("高德致命响应，止轮: " + fatal);
        }
        return out;
    }

    /** CF-B4：高德 info 字符串白名单分叉（R3-4 实锚：v5 仅 info 文本无数字码）——配额/密钥类
     * 致命响应立即止轮不退避烧配额；HTTP 非 200 网络面与其余 info 保持既有退避语义。
     * 字面取方案三族（contains 覆盖 *_DAILY_QUERY_OVER_LIMIT 变体族）。包可见=单测直验面。 */
    static boolean isFatalInfo(String info) {
        if (info == null || info.isBlank()) {
            return false;
        }
        String upper = info.toUpperCase(Locale.ROOT);
        return upper.contains("INVALID_USER_KEY")
                || upper.contains("DAILY_QUERY_OVER_LIMIT")
                || upper.contains("CUQPSLYEXCEEDED");
    }

    private List<AttractionRaw> doFetch(CrawlQuery query, int pageNum) {
        String region = query.region();
        boolean usedAdcode = region != null && region.matches("\\d{6}");
        int attempts = 0;
        while (true) {
            try {
                String url = buildUrl(region, pageNum);
                HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                        .timeout(Duration.ofSeconds(30))
                        .header("User-Agent", userAgent())
                        .GET().build();
                HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
                if (resp.statusCode() != 200) {
                    attempts++;
                    if (attempts <= props.getRetry().getMaxRetries()) {
                        backoff(attempts);
                        continue;
                    }
                    log.warn("[AmapText] HTTP {} city={} page={}", resp.statusCode(), query.city(), pageNum);
                    // CY-D2 op2：重试耗尽=失败不是空页（原因经 pageFailInfo 穿透组合器）
                    pageFailInfo.set("http " + resp.statusCode() + " after retries: city=" + query.city() + " page=" + pageNum);
                    throw new com.travel.crawl.exception.CrawlPageFetchFailedException(
                            "http " + resp.statusCode() + " after retries: city=" + query.city() + " page=" + pageNum);
                }
                JsonNode root = mapper.readTree(resp.body());
                if (root == null || !"1".equals(root.path("status").asText())) {
                    String info = root == null ? "null" : root.path("info").asText("");
                    if (isFatalInfo(info)) {
                        // CF-B4：配额/密钥类致命响应——不退避不重试，旗标透出由 fetch 止轮
                        fatalResponseInfo.set(info);
                        log.warn("[AmapText] 致命响应止轮: {} city={} page={}", info, query.city(), pageNum);
                        return List.of();
                    }
                    log.warn("[AmapText] 返回非成功: {}", info);
                    // 错误码退避重试（CUQPS/INVALID_USER_IP/网络抖动）
                    attempts++;
                    if (attempts <= props.getRetry().getMaxRetries()) {
                        backoff(attempts);
                        continue;
                    }
                    // CY-D2 op2：重试耗尽=失败不是空页（原因经 pageFailInfo 穿透组合器）
                    pageFailInfo.set("non-success info=" + info + " after retries: city=" + query.city() + " page=" + pageNum);
                    throw new com.travel.crawl.exception.CrawlPageFetchFailedException(
                            "non-success info=" + info + " after retries: city=" + query.city() + " page=" + pageNum);
                }
                long count = root.path("count").asLong(0);
                if (count == 0 && !usedAdcode && query.city() != null) {
                    String adcode = props.getAmap().cityAdcodeMap().get(query.city());
                    if (adcode != null && !adcode.isBlank()) {
                        // F110-B：城市名静默空（中文关键词问题）→ 自动 adcode 重试一次
                        log.warn("[AmapText] 城市名静默空，自动 adcode 重试: city={} adcode={}",
                                query.city(), adcode);
                        region = adcode;
                        usedAdcode = true;
                        continue;
                    }
                }
                return parsePois(root, query.city());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                // CY-D2 op2：被中断=失败不是空页（中断标志位保留先置再抛；原因经 pageFailInfo 透出）
                pageFailInfo.set("interrupted: city=" + query.city() + " page=" + pageNum);
                throw new com.travel.crawl.exception.CrawlPageFetchFailedException(
                        "interrupted: city=" + query.city() + " page=" + pageNum);
            } catch (com.travel.crawl.exception.CrawlPageFetchFailedException e) {
                // CY-D2 op2：重抛——失败异常不得被兜底 catch 拦截再判重试
                throw e;
            } catch (Exception e) {
                attempts++;
                log.warn("[AmapText] 搜索失败: city={} page={}, error={}", query.city(), pageNum,
                        e.getMessage());
                if (attempts <= props.getRetry().getMaxRetries()) {
                    backoff(attempts);
                    continue;
                }
                // CY-D2 op2：兜底异常重试耗尽=失败不是空页（原因经 pageFailInfo 穿透组合器）
                pageFailInfo.set("error after retries: city=" + query.city() + " page=" + pageNum + ", err=" + e.getMessage());
                throw new com.travel.crawl.exception.CrawlPageFetchFailedException(
                        "error after retries: city=" + query.city() + " page=" + pageNum + ", err=" + e.getMessage());
            }
        }
    }

    private void backoff(int attempt) {
        try {
            Thread.sleep(props.getRetry().getRetryBackoffBaseMs() * (1L << (attempt - 1)));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** 组装 v5 place/text 请求 URL（包可见，便于单元测试断言官方参数） */
    String buildUrl(String region, int pageNum) {
        return props.getAmap().getBaseUrl()
                + "?key=" + props.getAmap().getWebApiKey()
                + "&region=" + enc(region)
                + "&city_limit=true"
                + "&types=" + props.getAmap().getTypes()
                + "&page_num=" + pageNum
                + "&page_size=25"
                + "&show_fields=photos,business";
    }

    /** 解析 POI JSON（包可见，便于单元测试） */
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
            List<String> imageUrls = parseImageUrls(poi.path("photos"));
            String imageUrl = imageUrls.isEmpty() ? "" : imageUrls.get(0);
            String typeCode = poi.path("type_code").asText(
                    poi.path("typecode").asText(""));
            // CF-B2（R2-1 实测锚定映射）：show_fields business 组——opentime_week（周结构化，
            // 优先）/opentime_today（兜底）→ openHours 原文透传（解析归 knowledge/planning 侧
            // 既有 OpenHoursParser）；rating 字符串形态容错解析；tel/keytag/rectag/business_area
            // 不承接（无业务位）。只到 Raw 层（R5-4：导入面 Attraction.class 反序列化即丢，
            // metric 承接列 CG）——Raw 落盘 JSON 保留源数据=未来通道就绪即有米下锅。
            JsonNode biz = poi.path("business");
            String openHours = biz.path("opentime_week").asText("");
            if (openHours.isBlank()) {
                openHours = biz.path("opentime_today").asText("");
            }
            items.add(new AttractionRaw(
                    poi.path("id").asText(null),
                    name, city, poi.path("adname").asText(""),
                    deriveType(poi.path("type").asText("")),
                    "", lat, lng, poi.path("address").asText(""),
                    openHours, null, null, parseRating(biz.path("rating").asText("")), null,
                    deriveTags(typeCode, poi.path("type").asText("")),
                    "", imageUrl, "amap",
                    SourceConfidence.API, imageUrls,
                    LocalDateTime.now().toString()));
        }
        return items;
    }

    /** 图片候选（最多 3 张，https 规范化 + 域名白名单） */
    private List<String> parseImageUrls(JsonNode photos) {
        List<String> urls = new ArrayList<>();
        if (photos == null || !photos.isArray()) {
            return urls;
        }
        for (JsonNode p : photos) {
            String raw = p.path("url").asText("");
            String normalized = normalizeImageUrl(raw);
            if (normalized != null) {
                urls.add(normalized);
            }
            if (urls.size() >= 3) {
                break;
            }
        }
        return urls;
    }

    /** 图片 URL 规范化：http→https；仅允许 amap/autonavi 图床域名 */
    static String normalizeImageUrl(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        String u = url.startsWith("http://") ? "https://" + url.substring(7) : url;
        try {
            String host = URI.create(u).getHost();
            if (host != null) {
                String h = host.toLowerCase(Locale.ROOT);
                if (IMAGE_HOST_ALLOWED.stream().anyMatch(h::endsWith)) {
                    return u;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** CF-B2：v5 business.rating 为字符串形态（'4.5'）——解析容错（轻模型数值字段字符串
     * 形态判例族）：空白/非法返回 null 不抛出。包可见=单测直验面。 */
    static Double parseRating(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Double.parseDouble(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** typecode 前缀/类型名 → 业务标签（F110-B，配置可覆盖前缀映射） */
    String deriveTags(String typeCode, String typeName) {
        Set<String> tags = new LinkedHashSet<>();
        Map<String, List<String>> map = props.getAmap().typeTagMapAsMap();
        if (map != null) {
            for (Map.Entry<String, List<String>> e : map.entrySet()) {
                if (typeCode != null && typeCode.startsWith(e.getKey())) {
                    tags.addAll(e.getValue());
                    break;
                }
            }
        }
        // CK-D2c：兜底词族 yml 单源（type-derive-rules 同一规则表有序匹配；空=fail-fast 同 deriveType）
        if (tags.isEmpty()) {
            Map<String, List<String>> rules = props.getAmap().getTypeDeriveRules();
            if (rules == null || rules.isEmpty()) {
                throw new IllegalStateException("travel.crawl.amap.type-derive-rules 未配置（CK-D2c fail-fast）");
            }
            String t = typeName == null ? "" : typeName;
            for (Map.Entry<String, List<String>> e : rules.entrySet()) {
                for (String kw : e.getValue()) {
                    if (t.contains(kw)) {
                        tags.add(e.getKey());
                        break;
                    }
                }
            }
        }
        if (tags.isEmpty()) {
            // CV-B6（op1）：兜底标签中文化——typecode 未命中不再落英文键（label 键 committed）
            tags.add(fallbackLabel());
        }
        try {
            return mapper.writeValueAsString(new ArrayList<>(tags));
        } catch (Exception e) {
            return "[\"" + fallbackLabel() + "\"]";
        }
    }

    /** CQ-E2：兜底标签（travel.crawl.amap.fallback-type-label committed 载体；缺键=ISE 显性失败，
     *  E-33 例外登记：值已 committed 删键即显性优于静默；CK-D2c ISE 先例同形）。 */
    private String fallbackLabel() {
        String v = props.getAmap().getFallbackTypeLabel();
        if (v == null || v.isBlank()) {
            throw new IllegalStateException(
                    "travel.crawl.amap.fallback-type-label 未配置（CQ-E2 fail-fast：值已 committed，删键即显性失败优于静默）");
        }
        return v;
    }

    /** CQ-E2：兜底类型（travel.crawl.amap.fallback-type committed 载体；缺键=ISE 显性失败，同上）。 */
    private String fallbackType() {
        String v = props.getAmap().getFallbackType();
        if (v == null || v.isBlank()) {
            throw new IllegalStateException(
                    "travel.crawl.amap.fallback-type 未配置（CQ-E2 fail-fast：值已 committed，删键即显性失败优于静默）");
        }
        return v;
    }

    /** CK-D2c：分类词 yml 单源（travel.crawl.amap.type-derive-rules；type→[关键词]）。
     *  CV-B6（op1 计分制，#56）：各类型命中关键词数最多者胜；并列按
     *  travel.crawl.amap.type-derive-priority（新键，缺省=rules 既有顺序）；零命中→
     *  travel.crawl.amap.type-derive-fallback（新键，缺省=既有 fallback-type）。 */
    String deriveType(String poiType) {
        String t = poiType == null ? "" : poiType;
        Map<String, List<String>> rules = props.getAmap().getTypeDeriveRules();
        if (rules == null || rules.isEmpty()) {
            throw new IllegalStateException("travel.crawl.amap.type-derive-rules 未配置（CK-D2c fail-fast：影响入库 type 正确性禁静默）");
        }
        String bestType = null;
        int bestScore = 0;
        for (Map.Entry<String, List<String>> e : rules.entrySet()) {
            int score = 0;
            for (String kw : e.getValue()) {
                if (t.contains(kw)) {
                    score++;
                }
            }
            if (score > bestScore) {
                bestScore = score;
                bestType = e.getKey();
            } else if (score == bestScore && score > 0 && bestType != null) {
                // 并列：按 priority 键序（缺省=既有 rules 迭代序——后到者不覆盖先到者）
                List<String> priority = props.getAmap().getTypeDerivePriority();
                if (priority != null && priority.indexOf(e.getKey())
                        < priority.indexOf(bestType)) {
                    bestType = e.getKey();
                }
            }
        }
        if (bestType == null) {
            String fb = props.getAmap().getTypeDeriveFallback();
            return fb != null && !fb.isBlank() ? fb : fallbackType();
        }
        return bestType;
    }

    private String userAgent() {
        List<String> uas = props.getUserAgents();
        if (uas == null || uas.isEmpty()) {
            return "travel-planner-crawler/1.0";
        }
        return uas.get((int) (System.currentTimeMillis() % uas.size()));
    }

    private static String enc(String s) {
        return URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8);
    }
}
