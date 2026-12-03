package com.travel.knowledge.structquery;

import com.agentic.framework.structquery.exec.QueryExecutor;
import com.agentic.framework.structquery.model.StructQueryResult;
import com.agentic.framework.structquery.nl.SpecTranslator;
import com.agentic.framework.structquery.nl.TranslationResult;
import com.agentic.framework.structquery.schema.SchemaRegistry;
import com.travel.common.entity.attraction.Attraction;
import com.travel.knowledge.entity.AttractionMetric;
import com.travel.knowledge.repository.AttractionMapper;
import com.travel.knowledge.repository.AttractionMetricMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * CV-C8（op2）：NL Facade——翻译→执行→结果回补。OK→executor.execute（rateKey=
 * structquery:&lt;entity&gt;:&lt;userId&gt;，CV-C5 op3 契约）；列表型结果按 id 双表批量取
 * （t_attraction+t_attraction_metric）组装 {@link StructQueryRow} **保持 SQL 返回顺序**；
 * 聚合型结果（agg_value 面）直接透出 {@link AggregateRow}。非 OK/限流/超时=状态透出
 * （rejectReason 供 C9 shadow 日志与回退计数面，不含问句原文）。
 */
@Component
@ConditionalOnProperty(prefix = "agentic.structquery", name = "enabled",
        havingValue = "true", matchIfMissing = false)
public class StructQueryNlFacade {

    /** 查询答案（status ∈ OK/REJECTED/UNPARSEABLE/EMPTY/RATE_LIMITED/TIMEOUT/EXEC_ERROR/…）。 */
    public record StructQueryAnswer(String status, String entity, com.agentic.framework.structquery.model.StructQuerySpec spec,
                                    List<StructQueryRow> rows, List<AggregateRow> aggregate, String rejectReason) {

        public static StructQueryAnswer of(String status, String entity,
                                           com.agentic.framework.structquery.model.StructQuerySpec spec,
                                           List<StructQueryRow> rows, List<AggregateRow> aggregate,
                                           String rejectReason) {
            return new StructQueryAnswer(status, entity, spec, rows, aggregate, rejectReason);
        }
    }

    /** 行视图（rows 契约十二键；distanceKm=距离面派生列透出）。 */
    public record StructQueryRow(String id, String name, String city, String type, Double rating,
                                 Double ticketPrice, Boolean freeEntry, String openHours,
                                 Double lat, Double lng, Double distanceKm) {
    }

    /** 聚合视图（key=groupBy 列值；value=agg_value；count=COUNT(*) 面）。 */
    public record AggregateRow(String key, Object value, Object count) {
    }

    /** NL 未装配（agentic.structquery.nl.enabled=false）时的显式应答状态——引擎开启而翻译器关闭是合法组合。 */
    public static final String STATUS_NL_DISABLED = "NL_DISABLED";

    /** 可空=NL 翻译器未装配（引擎 enabled=true 而 nl.enabled=false 时本 Facade 仍被装配）。 */
    private final SpecTranslator translator;

    private final QueryExecutor executor;

    private final SchemaRegistry registry;

    private final AttractionMapper attractionMapper;

    private final AttractionMetricMapper metricMapper;

    /** CW-C5b + 审计修复：实体回补 SPI 列表（优先匹配注入实现，未注入时回退内置 backfillRows 保直构单测兼容）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private List<EntityResultAssembler> resultAssemblers = List.of();

    /**
     * CV 审计修复（P0 启动阻断）：Spring 注入构造——翻译器经 ObjectProvider 软化。
     * 原实现硬依赖 SpecTranslator bean，而该 bean 只在 nl.enabled=true 时装配；
     * 现网 Nacos 恰为"引擎开、NL 关"，knowledge 在生产模式下启动即败
     * （"required a bean of type SpecTranslator that could not be found"）。
     */
    @org.springframework.beans.factory.annotation.Autowired
    public StructQueryNlFacade(
            org.springframework.beans.factory.ObjectProvider<SpecTranslator> translator,
            QueryExecutor executor, SchemaRegistry registry,
            AttractionMapper attractionMapper, AttractionMetricMapper metricMapper) {
        this(translator.getIfAvailable(), executor, registry, attractionMapper, metricMapper);
    }

    public StructQueryNlFacade(SpecTranslator translator, QueryExecutor executor,
                               SchemaRegistry registry, AttractionMapper attractionMapper,
                               AttractionMetricMapper metricMapper) {
        this.translator = translator;
        this.executor = executor;
        this.registry = registry;
        this.attractionMapper = attractionMapper;
        this.metricMapper = metricMapper;
    }

    public StructQueryAnswer ask(String question, Map<String, Object> hints,
                                 String userId, String requestId) {
        if (translator == null) {
            return StructQueryAnswer.of(STATUS_NL_DISABLED, null, null, List.of(), List.of(),
                    "agentic.structquery.nl.enabled=false");
        }
        TranslationResult tr = translator.translate(question, hints);
        if (tr.status() != TranslationResult.Status.OK) {
            return StructQueryAnswer.of(tr.status().name(), tr.entity(), tr.spec(),
                    List.of(), List.of(), tr.rejectReason());
        }
        StructQueryResult result;
        try {
            result = executor.execute(registry.require(tr.entity()), tr.spec(),
                    "structquery:" + tr.entity() + ":" + (userId == null ? "anonymous" : userId));
        } catch (QueryExecutor.RejectException e) {
            return StructQueryAnswer.of(e.reason.toUpperCase(), tr.entity(), tr.spec(),
                    List.of(), List.of(), e.reason);
        } catch (Exception e) {
            return StructQueryAnswer.of("EXEC_ERROR", tr.entity(), tr.spec(),
                    List.of(), List.of(), e.getClass().getSimpleName());
        }
        boolean aggregateFace = !result.rows().isEmpty()
                && result.rows().get(0).fields() != null
                && result.rows().get(0).fields().containsKey("agg_value");
        if (aggregateFace) {
            List<AggregateRow> aggregate = new ArrayList<>();
            for (StructQueryResult.Row r : result.rows()) {
                Map<String, Object> f = r.fields() == null ? Map.of() : r.fields();
                Object key = f.entrySet().stream()
                        .filter(e -> !"agg_value".equals(e.getKey()) && !"agg_count".equals(e.getKey()))
                        .map(Map.Entry::getValue)
                        .findFirst().orElse(null);
                aggregate.add(new AggregateRow(key == null ? null : String.valueOf(key),
                        f.get("agg_value"), f.get("agg_count")));
            }
            return StructQueryAnswer.of("OK", tr.entity(), tr.spec(), List.of(), aggregate, null);
        }
        return StructQueryAnswer.of("OK", tr.entity(), tr.spec(),
                assembleRows(tr.entity(), result.rows()), List.of(), null);
    }

    /** CW-C5a：确定性 Spec 直入执行（跳过 NL；供 execute 端点与 DIRECT_SPEC 路径使用）。 */
    public StructQueryAnswer executeSpec(com.agentic.framework.structquery.model.StructQuerySpec spec,
                                         String entity, String userId) {
        StructQueryResult result;
        try {
            result = executor.execute(registry.require(entity), spec,
                    "structquery:" + entity + ":" + (userId == null ? "anonymous" : userId));
        } catch (QueryExecutor.RejectException e) {
            return StructQueryAnswer.of(e.reason.toUpperCase(), entity, spec,
                    List.of(), List.of(), e.reason);
        } catch (Exception e) {
            return StructQueryAnswer.of("EXEC_ERROR", entity, spec,
                    List.of(), List.of(), e.getClass().getSimpleName());
        }
        boolean aggregateFace = !result.rows().isEmpty()
                && result.rows().get(0).fields() != null
                && result.rows().get(0).fields().containsKey("agg_value");
        if (aggregateFace) {
            List<AggregateRow> aggregate = new ArrayList<>();
            for (StructQueryResult.Row r : result.rows()) {
                Map<String, Object> f = r.fields() == null ? Map.of() : r.fields();
                Object key = f.entrySet().stream()
                        .filter(e -> !"agg_value".equals(e.getKey()) && !"agg_count".equals(e.getKey()))
                        .map(Map.Entry::getValue)
                        .findFirst().orElse(null);
                aggregate.add(new AggregateRow(key == null ? null : String.valueOf(key),
                        f.get("agg_value"), f.get("agg_count")));
            }
            return StructQueryAnswer.of("OK", entity, spec, List.of(), aggregate, null);
        }
        return StructQueryAnswer.of("OK", entity, spec, assembleRows(entity, result.rows()), List.of(), null);
    }

    /** CW-C5b + 审计修复：优先派发给 EntityResultAssembler SPI，无匹配时回落双表回补。 */
    private List<StructQueryRow> assembleRows(String entity, List<StructQueryResult.Row> sqlRows) {
        if (resultAssemblers != null) {
            for (EntityResultAssembler assembler : resultAssemblers) {
                if (assembler != null && assembler.supports(entity)) {
                    return assembler.assemble(sqlRows);
                }
            }
        }
        return backfillRows(sqlRows);
    }

    /** 双表批量回补（id 对账 map；**SQL 返回顺序保持**——行序唯一排序面）。 */
    private List<StructQueryRow> backfillRows(List<StructQueryResult.Row> sqlRows) {
        List<Long> ids = sqlRows.stream()
                .map(r -> parseLong(r.id()))
                .filter(Objects::nonNull)
                .toList();
        Map<Long, Attraction> attractions = ids.isEmpty() ? Map.of()
                : nullSafe(attractionMapper.selectBatchIds(ids)).stream()
                .collect(Collectors.toMap(Attraction::getId, a -> a, (a, b) -> a));
        Map<Long, AttractionMetric> metrics = ids.isEmpty() ? Map.of()
                : nullSafe(metricMapper.selectBatchIds(ids)).stream()
                .collect(Collectors.toMap(AttractionMetric::getAttractionId, m -> m, (a, b) -> a));
        List<StructQueryRow> rows = new ArrayList<>();
        for (StructQueryResult.Row r : sqlRows) {
            Long id = parseLong(r.id());
            Attraction a = id == null ? null : attractions.get(id);
            AttractionMetric m = id == null ? null : metrics.get(id);
            Map<String, Object> f = r.fields() == null ? Map.of() : r.fields();
            rows.add(new StructQueryRow(
                    r.id(),
                    a != null ? a.getName() : null,
                    a != null ? a.getCity() : null,
                    a != null ? a.getType() : null,
                    m != null && m.getRating() != null ? m.getRating().doubleValue() : null,
                    m != null && m.getTicketPrice() != null ? m.getTicketPrice().doubleValue() : null,
                    m != null && m.getFreeEntry() != null ? m.getFreeEntry() == 1 : null,
                    m != null ? m.getOpenHours() : null,
                    a != null ? a.getLat() : null,
                    a != null ? a.getLng() : null,
                    f.get("distance_km") instanceof Number n ? n.doubleValue() : null));
        }
        return rows;
    }

    private static <T> List<T> nullSafe(List<T> list) {
        return list == null ? List.of() : list;
    }

    private static Long parseLong(String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        try {
            return Long.valueOf(id.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
