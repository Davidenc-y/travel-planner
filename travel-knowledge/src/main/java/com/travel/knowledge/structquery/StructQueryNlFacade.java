package com.travel.knowledge.structquery;

import com.agentic.framework.structquery.spring.StructQueryProperties;
import lombok.extern.slf4j.Slf4j;

import com.agentic.framework.structquery.exec.QueryContext;
import com.agentic.framework.structquery.exec.QueryExecutor;
import com.agentic.framework.structquery.model.StructQueryResult;
import com.agentic.framework.structquery.nl.SpecTranslator;
import com.agentic.framework.structquery.nl.TranslationResult;
import com.agentic.framework.structquery.schema.SchemaRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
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
@ConditionalOnProperty(prefix = StructQueryProperties.PREFIX, name = "enabled",
        havingValue = "true", matchIfMissing = false)
@Slf4j
public class StructQueryNlFacade {

    /** 查询答案（status ∈ OK/REJECTED/UNPARSEABLE/EMPTY/RATE_LIMITED/TIMEOUT/EXEC_ERROR/…）。 */
    public record StructQueryAnswer(String status, String entity, com.agentic.framework.structquery.model.StructQuerySpec spec,
                                    List<StructQueryRow> rows, List<AggregateRow> aggregate, String rejectReason,
                                    Boolean complete, Boolean truncated, String ordering) {

        /** CX-C6：六参兼容工厂（complete/truncated/ordering 缺省 null/null/""=旧行为）。 */
        public static StructQueryAnswer of(String status, String entity,
                                           com.agentic.framework.structquery.model.StructQuerySpec spec,
                                           List<StructQueryRow> rows, List<AggregateRow> aggregate,
                                           String rejectReason) {
            return of(status, entity, spec, rows, aggregate, rejectReason, null, null, "");
        }

        public static StructQueryAnswer of(String status, String entity,
                                           com.agentic.framework.structquery.model.StructQuerySpec spec,
                                           List<StructQueryRow> rows, List<AggregateRow> aggregate,
                                           String rejectReason,
                                           Boolean complete, Boolean truncated, String ordering) {
            return new StructQueryAnswer(status, entity, spec, rows, aggregate, rejectReason,
                    complete, truncated, ordering);
        }
    }

    /** 行视图（rows 契约十二键→CX-C6 十五键；distanceKm=距离面派生列透出）。 */
    public record StructQueryRow(String id, String name, String city, String type, Double rating,
                                 Double ticketPrice, Boolean freeEntry, String openHours,
                                 Double lat, Double lng, Double distanceKm,
                                 String district, String recommendedDuration, String description) {
    }

    /** 聚合视图（key=groupBy 列值；value=agg_value；count=COUNT(*) 面）。 */
    public record AggregateRow(String key, Object value, Object count) {
    }

    /** NL 未装配（agentic.structquery.nl.enabled=false）时的显式应答状态——引擎开启而翻译器关闭是合法组合。 */
    public static final String STATUS_NL_DISABLED = "NL_DISABLED";

    /** 可空=NL 翻译器未装配（引擎 enabled=true 而 nl.enabled=false 时本 Facade 仍被装配）。 */
    private final SpecTranslator translator;

    /** CY-C4b：确定性直入编译器（optional 字段注入不改构造器=直构单测零随迁；缺位=全走 LLM）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private DeterministicSpecCompiler deterministicCompiler;

    private final QueryExecutor executor;

    private final SchemaRegistry registry;

    // CX-C5：mapper 字段退役（AttractionResultAssembler 已承担实体回补，零重复）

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
            QueryExecutor executor, SchemaRegistry registry) {
        this(translator.getIfAvailable(), executor, registry);
    }

    /** CX-C5：mapper 参数退役（AttractionResultAssembler 承担实体回补）。 */
    public StructQueryNlFacade(SpecTranslator translator, QueryExecutor executor,
                               SchemaRegistry registry) {
        this.translator = translator;
        this.executor = executor;
        this.registry = registry;
    }

    /** CY-C4b：确定性直入——规则命中且通过校验=零模型调用；未命中或被校验拒绝=走 LLM 翻译器（含修复环）。 */
    private TranslationResult deterministicTranslate(String question, java.util.Map<String, Object> hints) {
        if (deterministicCompiler != null && question != null && !question.isBlank()) {
            Optional<DeterministicSpecCompiler.Spec> direct = deterministicCompiler.compile(question);
            if (direct.isPresent()) {
                try {
                    new com.agentic.framework.structquery.validate.DefaultSpecValidator(
                            registry.require("attraction"), true).validate(direct.get().spec());
                    return com.agentic.framework.structquery.nl.TranslationResult.of(
                            com.agentic.framework.structquery.nl.TranslationResult.Status.OK,
                            "attraction", direct.get().spec(), null);
                } catch (RuntimeException rejected) {
                    // 规则产物不合规（如 no_predicates / 值非法）：交给 LLM 翻译器
                }
            }
        }
        return translator.translate(question, hints);
    }

    public StructQueryAnswer ask(String question, Map<String, Object> hints,
                                 String userId, String requestId) {
        if (translator == null) {
            return StructQueryAnswer.of(STATUS_NL_DISABLED, null, null, List.of(), List.of(),
                    "agentic.structquery.nl.enabled=false");
        }
        TranslationResult tr = deterministicTranslate(question, hints);
        if (tr.status() != TranslationResult.Status.OK) {
            return StructQueryAnswer.of(tr.status().name(), tr.entity(), tr.spec(),
                    List.of(), List.of(), tr.rejectReason());
        }
        StructQueryResult result;
        try {
            result = executor.execute(registry.require(tr.entity()), tr.spec(),
                    new QueryContext("structquery:" + tr.entity() + ":" + (userId == null ? "anonymous" : userId),
                            tr.entity(), userId, requestId));   // CX-C5 审计修正：主路径同样透传审计主体四字段
        } catch (QueryExecutor.RejectException e) {
            return StructQueryAnswer.of(e.reason.toUpperCase(), tr.entity(), tr.spec(),
                    List.of(), List.of(), e.reason);
        } catch (Exception e) {
            // CY-C2b：错误面改截断异常消息（类名→消息，截 120 字符；不含堆栈）+ WARN
            log.warn("[StructQuery] 执行失败: entity={}, error={}", tr.entity(), e.toString());
            return StructQueryAnswer.of("EXEC_ERROR", tr.entity(), tr.spec(),
                    List.of(), List.of(), truncateMessage(e.toString()));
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
            return StructQueryAnswer.of("OK", tr.entity(), tr.spec(), List.of(), aggregate, null,
                    result.complete(), result.truncated(), result.ordering());
        }
        return StructQueryAnswer.of("OK", tr.entity(), tr.spec(),
                assembleRows(tr.entity(), result.rows()), List.of(), null,
                result.complete(), result.truncated(), result.ordering());
    }

    /** CW-C5a：确定性 Spec 直入执行（跳过 NL；供 execute 端点与 DIRECT_SPEC 路径使用）。 */
    public StructQueryAnswer executeSpec(com.agentic.framework.structquery.model.StructQuerySpec spec,
                                         String entity, String userId) {
        return executeSpec(spec, entity, userId, null);
    }

    /** CX-C5：requestId 透传（QueryContext 审计主体面）。 */
    public StructQueryAnswer executeSpec(com.agentic.framework.structquery.model.StructQuerySpec spec,
                                         String entity, String userId, String requestId) {
        StructQueryResult result;
        try {
            result = executor.execute(registry.require(entity), spec,
                    new QueryContext("structquery:" + entity + ":" + (userId == null ? "anonymous" : userId),
                            entity, userId, requestId));
        } catch (QueryExecutor.RejectException e) {
            return StructQueryAnswer.of(e.reason.toUpperCase(), entity, spec,
                    List.of(), List.of(), e.reason);
        } catch (Exception e) {
            // CY-C2b：错误面改截断异常消息（类名→消息，截 120 字符；不含堆栈）+ WARN
            log.warn("[StructQuery] 执行失败: entity={}, error={}", entity, e.toString());
            return StructQueryAnswer.of("EXEC_ERROR", entity, spec,
                    List.of(), List.of(), truncateMessage(e.toString()));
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
            return StructQueryAnswer.of("OK", entity, spec, List.of(), aggregate, null,
                    result.complete(), result.truncated(), result.ordering());   // CX-C6：与 ask 聚合分支同形
        }
        return StructQueryAnswer.of("OK", entity, spec, assembleRows(entity, result.rows()), List.of(), null,
                result.complete(), result.truncated(), result.ordering());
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
        // CX-C5：无匹配 assembler → 仅 id 行（不再 backfill 双表批量）
        log.warn("no_assembler entity={} rows={}", entity, sqlRows.size());
        return sqlRows.stream()
                .map(r -> new StructQueryRow(r.id(), null, null, null, null,
                        null, null, null, null, null, null,
                        null, null, null))   // CX-C6：三新字段缺省 null
                .toList();
    }

    /** CY-C2b：异常消息截断到 120 字符（不含堆栈；null 安全）。 */
    private static String truncateMessage(String message) {
        if (message == null) {
            return "";
        }
        return message.length() > 120 ? message.substring(0, 120) : message;
    }
}
