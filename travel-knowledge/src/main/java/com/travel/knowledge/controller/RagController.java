package com.travel.knowledge.controller;

import com.travel.common.result.R;
import com.travel.knowledge.rag.model.SearchResult;
import com.travel.knowledge.service.AttractionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * RAG 检索接口
 *
 * <p>供 travel-planning 模块通过 HTTP/Feign 调用的 RAG 检索端点。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/rag")
@RequiredArgsConstructor
public class RagController {

    private final AttractionService attractionService;

    /** CL-B1：检索出口消毒 Port（optional 注入=null=直构原行为；removal-only never-ADD）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.agentic.framework.core.content.ContentSanitizerPort contentSanitizerPort;

    /** CX-C1：openHours 覆盖引擎开关（unified=TimeRanges 单源缺省；legacy=OpenHoursParser 回退）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.travel.knowledge.rag.config.OpenHoursEngineProperties openHoursEngineProperties;

    /** CT-F2：shadow 双跑开关（默认 false=零行为；E-33 观测纪律）。CX-A2：读业务键，committed 载体
     *  {@code travel.structquery.shadow-enabled: true}（审计修正：初稿把载体挂在 agentic.structquery 下=死键，
     *  致开关静默变 false；现与迁移前生效值一致）。 */
    @org.springframework.beans.factory.annotation.Value("${travel.structquery.shadow-enabled:false}")
    private boolean shadowEnabled;

    /** CT-F2：shadow 对照记录（business vs framework 编译器管线；仅观测不改返回面）。 */
    record ShadowReport(int businessAfter, int frameworkAfter, int diffIds,
                        int nullPriceDivergence, int ratingZeroDivergence, int hoursParseDivergence) {
    }

    /** CV-direct：SearchResult.freeEntry（Boolean 三态）→ freeOnly 过滤器取值（null=未知/1=免费/0=收费）。 */
    static Integer freeEntryOf(SearchResult r) {
        Boolean free = r.getFreeEntry();
        return free == null ? null : (free ? 1 : 0);
    }

    /** CT-F2：shadow 双跑纯函数（包可见=单测直连面）——同源 spec+同构行集，
     *  框架 InMemoryCompiler.apply vs 业务 apply 产出的 id 集比对+三分歧面计数。
     *  preResults=业务过滤前候选；businessIds=业务过滤后存活 id 集。 */
    static ShadowReport shadowCompare(com.travel.knowledge.rag.support.ConstraintRequestParams params,
                                      List<SearchResult> preResults, java.util.Set<String> businessIds,
                                      java.util.function.Function<SearchResult, BigDecimal> priceOf,
                                      java.util.function.Function<SearchResult, BigDecimal> ratingOf) {
        var spec = params.toSpec();
        // 行 fields 键=物理列名（m.*；F1④ yml schema 语义锚同形；SchemaCatalog 全接口 stub）
        com.agentic.framework.structquery.schema.SchemaCatalog catalog = new com.agentic.framework.structquery.schema.SchemaCatalog() {
            @Override
            public com.agentic.framework.structquery.schema.SchemaCatalog.FieldSpec field(String name) {
                return switch (name) {
                    case "rating" -> new com.agentic.framework.structquery.schema.SchemaCatalog.FieldSpec(
                            "m.rating", "double", null, null, false, false, "desc", null);
                    case "ticket_price" -> new com.agentic.framework.structquery.schema.SchemaCatalog.FieldSpec(
                            "m.ticket_price", "decimal", null, null, false, false, "asc", null);
                    case "free_entry" -> new com.agentic.framework.structquery.schema.SchemaCatalog.FieldSpec(
                            "m.free_entry", "int", null, null, false, false, "desc", null);
                    case "open_hours" -> new com.agentic.framework.structquery.schema.SchemaCatalog.FieldSpec(
                            "m.open_hours", "string", null, null, false, false, "desc", null);
                    default -> null;
                };
            }

            /** CV-C1（op4）：匿名 catalog 增 geo()（与 knowledge yml geo 同值 a.lat/a.lng；
             *  shadow 恒零 DistanceClause=不触距离面，仅声明完备性）。 */
            @Override
            public com.agentic.framework.structquery.schema.SchemaCatalog.GeoSpec geo() {
                return new com.agentic.framework.structquery.schema.SchemaCatalog.GeoSpec("a.lat", "a.lng");
            }

            @Override
            public java.util.Set<String> sortKeys() {
                return java.util.Set.of("rating", "ticket_price");
            }

            @Override
            public int maxTopN() {
                return 20;
            }

            @Override
            public long queryTimeoutMs() {
                return 3000;
            }

            @Override
            public int maxRows() {
                return 200;
            }
        };
        List<com.agentic.framework.structquery.model.StructQueryResult.Row> rows = new java.util.ArrayList<>();
        int nullPriceDivergence = 0;
        int ratingZeroDivergence = 0;
        int hoursParseDivergence = 0;
        for (SearchResult r : preResults) {
            BigDecimal price = priceOf.apply(r);
            BigDecimal rating = ratingOf.apply(r);
            Map<String, Object> f = new java.util.LinkedHashMap<>();
            f.put("m.rating", rating);
            f.put("m.ticket_price", price);
            f.put("m.free_entry", Boolean.TRUE.equals(r.getFreeEntry()) ? 1 : 0);
            f.put("m.open_hours", r.getOpenHours());
            rows.add(new com.agentic.framework.structquery.model.StructQueryResult.Row(r.getDocId(), f));
            // 三分歧面计数（F1③ 登记面的量化观测点）
            if (price == null || price.signum() <= 0) {
                nullPriceDivergence++;
            }
            if (rating == null || rating.signum() == 0) {
                ratingZeroDivergence++;
            }
            String h = r.getOpenHours();
            if (h == null || h.indexOf('-') <= 0) {
                hoursParseDivergence++;
            }
        }
        var compiler = new com.agentic.framework.structquery.compile.InMemoryCompiler();
        var frameworkOut = compiler.apply(spec, catalog, rows);
        java.util.Set<String> frameworkIds = new java.util.HashSet<>();
        for (var row : frameworkOut) {
            frameworkIds.add(row.id());
        }
        int diff = 0;
        for (var r : preResults) {
            boolean inB = businessIds.contains(r.getDocId());
            boolean inF = frameworkIds.contains(r.getDocId());
            if (inB != inF) {
                diff++;
            }
        }
        return new ShadowReport(businessIds.size(), frameworkIds.size(), diff,
                nullPriceDivergence, ratingZeroDivergence, hoursParseDivergence);
    }

    /** CL-B1：每卡自由文本字段过 sanitize（title/snippet=RagResult 父类字段；控制字符剥离+词面消毒）。 */
    private List<SearchResult> sanitizeCards(List<SearchResult> results) {
        if (contentSanitizerPort == null || results == null || results.isEmpty()) {
            return results;
        }
        for (SearchResult card : results) {
            if (card.getTitle() != null) {
                card.setTitle(contentSanitizerPort.sanitize(card.getTitle()));
            }
            if (card.getSnippet() != null) {
                card.setSnippet(contentSanitizerPort.sanitize(card.getSnippet()));
            }
        }
        return results;
    }

    /**
     * RAG 检索
     *
     * @param ragType 策略类型（naive/hybrid/self_rag/corrective_rag），缺省走 auto 路由
     * @param query   查询文本
     * @param topK    返回结果数（默认 10）
     * @return 检索结果列表
     */
    /** 兼容既有 10 参直调测试（ids 缺省 null=无白名单过滤）。 */
    public R<List<SearchResult>> search(String ragType, String query, int topK,
                                        String ticketPriceMax, String ratingMin,
                                        String openHoursAfter, String openHoursBefore,
                                        String constraintTopN, String sortBy, Boolean freeOnly) {
        return search(ragType, query, topK, ticketPriceMax, ratingMin,
                openHoursAfter, openHoursBefore, constraintTopN, sortBy, freeOnly, null);
    }

    @GetMapping("/search")
    public R<List<SearchResult>> search(
            @RequestParam(required = false) String ragType,
            @RequestParam String query,
            @RequestParam(required = false, defaultValue = "10") int topK,
            @RequestParam(required = false) String ticketPriceMax,
            @RequestParam(required = false) String ratingMin,
            @RequestParam(required = false) String openHoursAfter,
            @RequestParam(required = false) String openHoursBefore,
            @RequestParam(required = false) String constraintTopN,
            @RequestParam(required = false) String sortBy,
            @RequestParam(required = false) Boolean freeOnly,
            @RequestParam(required = false) String ids) { // CW-C5b：FILTER_THEN_RANK 可选 id 白名单（逗号分隔，缺省 null=旧行为）
        // G-2：输入护栏——空/超长/控制字符统一友好拒绝（不暴露内部细节，与前端 input-guard 对齐）
        if (query == null || query.isBlank()) {
            return R.fail(40001, "查询内容为空");
        }
        String trimmed = query.trim();
        if (trimmed.length() > 500) {
            return R.fail(40001, "查询内容过长（≤500字），请精简后重试");
        }
        if (trimmed.chars().anyMatch(c -> Character.isISOControl(c) && c != '\n' && c != '\t')) {
            return R.fail(40001, "查询内容包含非法控制字符");
        }
        // topK 范围护栏
        if (topK < 1 || topK > 50) {
            topK = Math.max(1, Math.min(topK, 50));
        }
        log.info("[RagController] ragType={}, query={}, topK={}", ragType, com.travel.common.util.LogHash.of(trimmed), topK);   // CX-B6（S-15）
        // H-1：缺省走 auto 自主路由（三层递进：supervisor→llm→heuristic），不再硬编码 hybrid
        String type = (ragType == null || ragType.isBlank()) ? "auto" : ragType;
        // CM-F2：参数前置构建+约束 dispatch 重载（旁路缓存+前置过滤）；post-retrieval 链保留=兜底
        var params = com.travel.knowledge.rag.support.ConstraintRequestParams.of( // CX-C1：引擎开关注入
                ticketPriceMax, ratingMin, openHoursAfter, openHoursBefore, constraintTopN, sortBy,
                freeOnly, openHoursEngineProperties == null ? null : openHoursEngineProperties.getOpenHoursEngine()); // CO-D1：透传
        List<SearchResult> results = sanitizeCards(
                attractionService.search(trimmed, type, topK, params));
        java.util.function.Function<SearchResult, java.math.BigDecimal> priceOf =
                r -> r.getTicketPrice() == null ? null : java.math.BigDecimal.valueOf(r.getTicketPrice());
        java.util.function.Function<SearchResult, java.math.BigDecimal> ratingOf =
                r -> r.getRating() == null ? null : java.math.BigDecimal.valueOf(r.getRating());
        // CV-direct（freeOnly 清空缺陷）：原 `r -> null` 使 CO-D1 透传后的 freeOnly=true 在后置链
        // 清空全部候选（filterByFreeOnly 仅保留取值 1 者）——改读 SearchResult.freeEntry
        java.util.function.Function<SearchResult, Integer> freeOf = RagController::freeEntryOf;
        java.util.function.Function<SearchResult, String> hoursOf = SearchResult::getOpenHours;
        // CM-F3：计数双载体同源（SearchResult 字段 + X-Constraint-Filtered 头=E2E 探针）
        int[] counts = new int[3];
        // CT-F2：shadow 双跑（toggle 默认 false=零行为；同源 spec+行集→框架编译器对照，
        // 仅落观测计数不改返回面；异常 WARN 降级=fail-safe 不 fail-fast）
        java.util.Set<String> businessIds = null;
        List<SearchResult> preResults = results;
        results = sanitizeCards(params.apply(results, priceOf, ratingOf, freeOf, hoursOf, counts));
        if (shadowEnabled && !params.absent()) {
            try {
                businessIds = new java.util.HashSet<>();
                for (SearchResult r : results) {
                    businessIds.add(r.getDocId());
                }
                ShadowReport rep = shadowCompare(params, preResults, businessIds, priceOf, ratingOf);
                log.info("[ConstraintShadow] business={} framework={} diff={} nullPrice={} ratingZero={} hoursParse={}",
                        rep.businessAfter(), rep.frameworkAfter(), rep.diffIds(),
                        rep.nullPriceDivergence(), rep.ratingZeroDivergence(), rep.hoursParseDivergence());
            } catch (Exception shadowEx) {
                log.warn("[ConstraintShadow] shadow 对照失败（保持业务面）: {}", shadowEx.toString());
            }
        }
        if (counts[0] != counts[1] || counts[2] > 0) {
            for (SearchResult r : results) {
                r.setConstraintFilteredBefore(counts[0]);
                r.setConstraintFilteredAfter(counts[1]);
                r.setConstraintFilteredUnknown(counts[2]);
            }
            try {
                var resp = org.springframework.web.context.request.RequestContextHolder
                        .getRequestAttributes() instanceof org.springframework.web.context.request.ServletRequestAttributes sra
                        ? sra.getResponse() : null;
                if (resp != null) {
                    resp.setHeader("X-Constraint-Filtered",
                            counts[0] + "/" + counts[1] + "/" + counts[2]);
                }
            } catch (Exception ignore) {
                // 无 servlet 面（单测/直构）=头承载跳过（字段面已承载）
            }
        }
        if (ids != null && !ids.isBlank()) {
            results = filterByIds(results, ids);
        }
        return R.ok(results);
    }

    /** CW-C5b：按逗号分隔 id 集合过滤候选并保持既有语义序（FILTER_THEN_RANK 面）。 */
    static List<SearchResult> filterByIds(List<SearchResult> results, String idsCsv) {
        if (results == null || results.isEmpty() || idsCsv == null || idsCsv.isBlank()) {
            return results;
        }
        java.util.Set<String> allowed = new java.util.HashSet<>();
        for (String s : idsCsv.split(",")) {
            if (!s.isBlank()) {
                allowed.add(s.trim());
            }
        }
        if (allowed.isEmpty()) {
            return results;
        }
        return results.stream()
                .filter(r -> r.getDocId() != null && allowed.contains(r.getDocId()))
                .toList();
    }
}
