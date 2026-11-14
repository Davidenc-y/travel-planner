package com.travel.knowledge.rag.compile;

import com.agentic.framework.structquery.compile.SpecCompiler;
import com.agentic.framework.structquery.model.StructQuerySpec;
import com.agentic.framework.structquery.schema.SchemaCatalog;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * CN-D9b：ES 约束编译器（SPI 业务实现）。语义来源=RagFilterBuilder esQuery 约束重载
 * 面**逐字翻译**（range rating gte / range ticketPrice lte / term free_entry==1；
 * 访问器包级=跨包不可达，故以本文件 Carriable 提取面替代 ConstraintRequestParams 引用
 * ——重载面适配=语义复制同 D7 族，披露）。产物=ES bool filter 描述（map 形态，sql 槽
 * 承载）；完整查询体（intent/queryText 主查询）=spec 外上下文（D9c 接线合流）。
 */
public class EsSpecCompiler implements SpecCompiler {

    public static final String NAME = "es";

    /** ES/Milvus 可承载约束提取面（三参：ticketPriceMax/ratingMin/freeOnly）。 */
    record Carriable(BigDecimal ticketPriceMax, BigDecimal ratingMin, Boolean freeOnly) {

        boolean absent() {
            return ticketPriceMax == null && ratingMin == null && freeOnly == null;
        }
    }

    static Carriable carriableOf(StructQuerySpec spec) {
        if (spec == null || spec.predicates() == null) {
            return new Carriable(null, null, null);
        }
        BigDecimal priceMax = null;
        BigDecimal ratingMin = null;
        Boolean freeOnly = null;
        for (StructQuerySpec.Predicate p : spec.predicates()) {
            switch (p.field()) {
                case "ticket_price" -> priceMax = toBigDecimal(p.value());
                case "rating" -> ratingMin = toBigDecimal(p.value());
                case "free_entry" -> {
                    BigDecimal v = toBigDecimal(p.value());
                    freeOnly = v != null && v.intValue() == 1;
                }
                default -> { /* 非 ES/Milvus 面字段（如 sqlOnly 距离）=忽略 */ }
            }
        }
        return new Carriable(priceMax, ratingMin, freeOnly);
    }

    private static BigDecimal toBigDecimal(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof BigDecimal bd) {
            return bd;
        }
        if (v instanceof Number n) {
            return BigDecimal.valueOf(n.doubleValue());
        }
        try {
            return new BigDecimal(v.toString().trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Override
    public boolean supports(SchemaCatalog catalog, StructQuerySpec spec) {
        return !carriableOf(spec).absent();
    }

    @Override
    public CompiledQuery compile(SchemaCatalog catalog, StructQuerySpec spec) {
        Carriable c = carriableOf(spec);
        if (c.absent()) {
            throw new IllegalStateException("es compile-face: no carriable constraints");
        }
        var filters = new java.util.ArrayList<Map<String, Object>>();
        // RagFilterBuilder.esQuery 约束段逐字：range rating gte / range ticketPrice lte /
        // term free_entry 1
        if (c.ratingMin() != null) {
            filters.add(Map.of("range", Map.of("rating", Map.of("gte", c.ratingMin().doubleValue()))));
        }
        if (c.ticketPriceMax() != null) {
            filters.add(Map.of("range", Map.of("ticketPrice", Map.of("lte", c.ticketPriceMax().doubleValue()))));
        }
        if (Boolean.TRUE.equals(c.freeOnly())) {
            filters.add(Map.of("term", Map.of("free_entry", 1)));
        }
        String boolJson = String.valueOf(Map.of("bool", Map.of("filters", filters)));
        // sql 槽承载编译产物描述（D9c 接线消费；inMemoryFace=false=非内存路由标记）
        return new CompiledQuery(boolJson, List.of());
    }
}
