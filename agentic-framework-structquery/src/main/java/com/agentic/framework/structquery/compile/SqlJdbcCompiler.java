package com.agentic.framework.structquery.compile;

import com.agentic.framework.structquery.exec.ReadOnlyDataSourceProvider;
import com.agentic.framework.structquery.model.StructQuerySpec;
import com.agentic.framework.structquery.plan.DefaultPlanBuilder;
import com.agentic.framework.structquery.plan.LogicalPlan;
import com.agentic.framework.structquery.plan.PhysicalPlan;
import com.agentic.framework.structquery.plan.PhysicalPlanCompiler;
import com.agentic.framework.structquery.plan.PlanBuilder;
import com.agentic.framework.structquery.schema.SchemaCatalog;

import java.util.ArrayList;
import java.util.List;

import javax.sql.DataSource;

/**
 * CW-C2b：计划驱动 SQL 编译器（物理计划面）——渲染逻辑自 {@link SqlTemplateCompiler}
 * 逐字搬运（TEMPLATE/TAIL、haversine 派生表、WHERE 括号组、GROUP BY/HAVING、
 * ORDER BY、LIMIT 绑定全同形），仅将"读 Spec"改为"读 LogicalPlan 节点"。
 * 字节等价锚=SqlJdbcCompilerEquivalenceTest（legacy vs new 逐字符比对）。
 * supports=同 SqlTemplateCompiler 四重收缩 + 计划含 PostFilter=false（C3 接内存后过滤）。
 */
public class SqlJdbcCompiler implements PhysicalPlanCompiler, SpecCompiler {

    public static final String NAME = "sql-jdbc";

    private static final int DEFAULT_TOP_N = 10;

    /** CV-C4b：SQL 面已实现过滤算子集（同 SqlTemplateCompiler.SQL_RENDER_OPS 逐字）。 */
    private static final java.util.Set<StructQuerySpec.Op> SQL_RENDER_OPS =
            java.util.Set.of(StructQuerySpec.Op.EQ, StructQuerySpec.Op.NEQ,
                    StructQuerySpec.Op.GT, StructQuerySpec.Op.LT,
                    StructQuerySpec.Op.GTE, StructQuerySpec.Op.LTE,
                    StructQuerySpec.Op.IN, StructQuerySpec.Op.NIN);

    private final ReadOnlyDataSourceProvider provider;

    private final PlanBuilder planBuilder;

    public SqlJdbcCompiler(ReadOnlyDataSourceProvider provider) {
        this.provider = provider;
        this.planBuilder = new DefaultPlanBuilder();
    }

    /** 只读源可用（缺配=null → false；同 SqlTemplateCompiler.readOnlySourceAvailable）。 */
    public boolean readOnlySourceAvailable() {
        if (provider == null) {
            return false;
        }
        try {
            DataSource ds = provider.readonlyDataSource();
            return ds != null;
        } catch (Exception e) {
            return false;
        }
    }

    /** SpecCompiler 面：同 SqlTemplateCompiler.supports 四重收缩（逐字条件）。 */
    @Override
    public boolean supports(SchemaCatalog catalog, StructQuerySpec spec) {
        if (!readOnlySourceAvailable()) {
            return false;
        }
        if (catalog == null || catalog.selectColumns().isEmpty()
                || catalog.tableFromJoin() == null || catalog.tableFromJoin().isBlank()) {
            return false;
        }
        List<StructQuerySpec.Predicate> predicates = spec.predicates() == null
                ? List.of() : spec.predicates();
        if (spec.distance() != null && catalog.geo() == null) {
            return false;
        }
        if (spec.aggregate() != null && (spec.distance() != null || spec.sortBy() != null)) {
            return false;
        }
        for (StructQuerySpec.Predicate p : predicates) {
            if (!SQL_RENDER_OPS.contains(p.op())) {
                return false;
            }
            var fs = catalog.field(p.field());
            if (fs != null && fs.sqlOnly()) {
                return false;
            }
        }
        return true;
    }

    /**
     * PhysicalPlanCompiler 面：支持含 PostFilter 的计划（下推段交 SQL 渲染，residual 留给 QueryExecutor 内存后过滤）。
     */
    @Override
    public boolean supports(SchemaCatalog catalog, LogicalPlan plan) {
        LogicalPlan.PlanShape s = LogicalPlan.PlanShape.of(plan);
        LogicalPlan.DistanceFilter dist = s.distanceFilter();
        LogicalPlan.Aggregate agg = s.aggregate();
        if (!readOnlySourceAvailable()) {
            return false;
        }
        if (catalog == null || catalog.selectColumns().isEmpty()
                || catalog.tableFromJoin() == null || catalog.tableFromJoin().isBlank()) {
            return false;
        }
        if (dist != null && catalog.geo() == null) {
            return false;
        }
        if (agg != null && (dist != null || s.sort() != null)) {
            return false;
        }
        LogicalPlan.Filter filter = s.filter();
        List<LogicalPlan.Predicate> predicates = filter == null ? List.of() : filter.conjuncts();
        LogicalPlan.OrFilter orFilter = s.orFilter();
        List<List<LogicalPlan.Predicate>> orGroups = orFilter == null ? List.of() : orFilter.groups();
        if (orGroups != null) {
            for (List<LogicalPlan.Predicate> group : orGroups) {
                for (LogicalPlan.Predicate p : group) {
                    if (!SQL_RENDER_OPS.contains(p.op())) {
                        return false;
                    }
                    var fs = catalog.field(p.field());
                    if (fs != null && fs.sqlOnly()) {
                        return false;
                    }
                }
            }
        }
        for (LogicalPlan.Predicate p : predicates) {
            if (!SQL_RENDER_OPS.contains(p.op())) {
                return false;
            }
            var fs = catalog.field(p.field());
            if (fs != null && fs.sqlOnly()) {
                return false;
            }
        }
        return true;
    }

    /** PhysicalPlanCompiler 面：计划 → PhysicalPlan（含 PostFilter 时 SQL 拉取 maxRows+1 交后过滤，无 PostFilter 时逐字同 legacy）。 */
    @Override
    public PhysicalPlan compile(SchemaCatalog catalog, LogicalPlan plan) {
        LogicalPlan.PlanShape s = LogicalPlan.PlanShape.of(plan);
        LogicalPlan.PostFilter pf = s.postFilter();
        List<LogicalPlan.Predicate> residual = pf == null || pf.residual() == null ? List.of() : pf.residual();
        CompiledQuery q = render(catalog, plan, !residual.isEmpty());
        return new PhysicalPlan(q.sql(), q.bindings(), residual, true, orderingOf(plan));
    }

    /** SpecCompiler 面：spec → DefaultPlanBuilder 建计划 → 渲染（与 legacy 字节等价）。 */
    @Override
    public CompiledQuery compile(SchemaCatalog catalog, StructQuerySpec spec) {
        if (catalog == null) {
            throw new IllegalStateException("compile-face catalog required (declared head assembly)");
        }
        LogicalPlan plan = planBuilder.build(catalog, spec);
        CompiledQuery q = render(catalog, plan, false);
        return new CompiledQuery(q.sql(), q.bindings());
    }

    /** 渲染核心（逐字搬运 SqlTemplateCompiler.compile/compileAggregate 语义，键面改读节点）。 */
    private CompiledQuery render(SchemaCatalog catalog, LogicalPlan plan, boolean hasPostFilter) {
        LogicalPlan.PlanShape s = LogicalPlan.PlanShape.of(plan);
        LogicalPlan.Aggregate agg = s.aggregate();
        LogicalPlan.Limit limit = s.limit();
        int topN = hasPostFilter
                ? catalog.maxRows() + 1
                : 1 + (limit != null && limit.n() > 0 ? limit.n() : Math.min(DEFAULT_TOP_N, catalog.maxTopN()));
                // CX-C3 审计修正：无后过滤面同样取 topN+1 哨兵行（执行器据此判截断）

        if (agg != null) {
            return renderAggregate(catalog, s, agg, topN);
        }
        LogicalPlan.DistanceFilter dist = s.distanceFilter();
        com.agentic.framework.structquery.schema.SchemaCatalog.GeoSpec geo =
                dist != null ? catalog.geo() : null;
        StringBuilder body = new StringBuilder("SELECT ")
                .append(String.join(", ", catalog.selectColumns()));
        List<Object> bindings = new ArrayList<>();
        if (dist != null && geo == null) {
            throw new IllegalStateException(
                    "distance face requires catalog.geo (lat/lng column declaration; fail-closed)");
        }
        if (dist != null) {
            body.append(", ROUND(6371 * 2 * ASIN(SQRT(POW(SIN((RADIANS(?) - RADIANS(")
                    .append(geo.latColumn()).append(")) / 2), 2) + COS(RADIANS(")
                    .append(geo.latColumn()).append(")) * COS(RADIANS(?)) * POW(SIN((RADIANS(?) - RADIANS(")
                    .append(geo.lngColumn()).append(")) / 2), 2))), 3) AS distance_km");
            bindings.add(dist.ref().lat());
            bindings.add(dist.ref().lat());
            bindings.add(dist.ref().lng());
        }
        body.append(" FROM ").append(catalog.tableFromJoin());
        String where = whereClause(catalog, s, bindings);
        if (!where.isEmpty()) {
            body.append(where);
        }
        LogicalPlan.Sort sort = s.sort();
        if (sort != null) {
            // CX-C3：多键排序——收集 (column,dir) 后单次 ORDER BY（距离键走派生表外层）
            List<String> orderParts = new ArrayList<>();
            for (LogicalPlan.OrderKey key : sort.keys()) {
                if (LogicalPlan.PlanShape.DISTANCE_KEY.equals(key.field())) {
                    continue; // distance 排序走派生表外层（下方）
                }
                var fs = catalog.field(key.field());
                if (fs == null || fs.column() == null) {
                    throw new IllegalStateException(
                            "compile-face sort whitelist reject: " + key.field());
                }
                orderParts.add("(" + fs.column() + " IS NULL), " + fs.column() + (key.ascending() ? " ASC" : " DESC")); // CY-C1：缺失值（NULL）不参与排名
            }
            if (!orderParts.isEmpty()) {
                body.append(" ORDER BY ").append(String.join(", ", orderParts));
            }
        }
        String sql;
        if (dist == null) {
            sql = body + " LIMIT ?";
            bindings.add(topN);
        } else {
            sql = "SELECT * FROM (" + body + ") t WHERE t.distance_km <= ?"
                    + (dist.sortByDistance() ? " ORDER BY t.distance_km ASC" : "")
                    + " LIMIT ?";
            bindings.add(dist.radiusKm());
            bindings.add(topN);
        }
        return new CompiledQuery(sql, List.copyOf(bindings));
    }

    /** 聚合面渲染（逐字搬运 compileAggregate；方向读 agg.sortDesc()，null=DESC 缺省）。 */
    private CompiledQuery renderAggregate(SchemaCatalog catalog, LogicalPlan.PlanShape s,
                                          LogicalPlan.Aggregate agg, int topN) {
        StringBuilder body = new StringBuilder("SELECT ");
        List<Object> bindings = new ArrayList<>();
        if (agg.groupBy() != null && !agg.groupBy().isEmpty()) {
            var gfs = catalog.field(agg.groupBy().get(0));
            if (gfs == null || gfs.column() == null) {
                throw new IllegalStateException(
                        "compile-face groupBy whitelist reject: " + agg.groupBy().get(0));
            }
            body.append(gfs.column()).append(", ");
        }
        body.append(aggExpression(catalog, agg))
                .append(" AS agg_value, COUNT(*) AS agg_count")
                .append(" FROM ").append(catalog.tableFromJoin());
        String where = whereClause(catalog, s, bindings);
        if (!where.isEmpty()) {
            body.append(where);
        }
        if (agg.groupBy() != null && !agg.groupBy().isEmpty()) {
            body.append(" GROUP BY ").append(catalog.field(agg.groupBy().get(0)).column());
            if (agg.havingOp() != null) {
                body.append(" HAVING ").append(aggExpression(catalog, agg))
                        .append(' ').append(comparisonOp(agg.havingOp())).append(" ?");
                bindings.add(agg.havingValue());
            }
            body.append(" ORDER BY agg_value ")
                    .append(agg.sortDesc() == null || agg.sortDesc() ? "DESC" : "ASC");   // CX-C3
        }
        String sql = body + " LIMIT ?";
        bindings.add(topN);
        return new CompiledQuery(sql, List.copyOf(bindings));
    }

    /** WHERE 面（逐字搬运 whereClause；Filter=AND 链、OrFilter=括号组）。 */
    private String whereClause(SchemaCatalog catalog, LogicalPlan.PlanShape s, List<Object> bindings) {
        LogicalPlan.Filter filter = s.filter();
        LogicalPlan.OrFilter orFilter = s.orFilter();
        List<LogicalPlan.Predicate> predicates = filter == null ? List.of() : filter.conjuncts();
        List<List<LogicalPlan.Predicate>> orGroups = orFilter == null ? List.of() : orFilter.groups();
        if (orGroups == null || orGroups.isEmpty()) {
            if (predicates.isEmpty()) {
                return "";
            }
            StringBuilder sb = new StringBuilder(" WHERE ");
            appendPredicateChain(catalog, predicates, sb, bindings);
            return sb.toString();
        }
        StringBuilder sb = new StringBuilder(" WHERE ");
        boolean first = true;
        if (!predicates.isEmpty()) {
            sb.append('(');
            appendPredicateChain(catalog, predicates, sb, bindings);
            sb.append(')');
            first = false;
        }
        for (List<LogicalPlan.Predicate> group : orGroups) {
            if (!first) {
                sb.append(" OR ");
            }
            sb.append('(');
            appendPredicateChain(catalog, group, sb, bindings);
            sb.append(')');
            first = false;
        }
        return sb.toString();
    }

    /** 谓词 AND 链拼接（逐字搬运 appendPredicateChain）。 */
    private void appendPredicateChain(SchemaCatalog catalog, List<LogicalPlan.Predicate> preds,
                                      StringBuilder sb, List<Object> bindings) {
        for (int i = 0; i < preds.size(); i++) {
            LogicalPlan.Predicate p = preds.get(i);
            var fs = catalog.field(p.field());
            if (fs == null || fs.column() == null) {
                throw new IllegalStateException(
                        "compile-face whitelist reject: " + p.field());
            }
            if (i > 0) {
                sb.append(" AND ");
            }
            switch (p.op()) {
                case EQ -> sb.append(fs.column()).append(" = ?");
                case NEQ -> sb.append(fs.column()).append(" <> ?");
                case GT -> sb.append(fs.column()).append(" > ?");
                case LT -> sb.append(fs.column()).append(" < ?");
                case GTE -> sb.append(fs.column()).append(" >= ?");
                case LTE -> sb.append(fs.column()).append(" <= ?");
                case IN, NIN -> {
                    sb.append(fs.column()).append(p.op() == StructQuerySpec.Op.IN ? " IN (" : " NOT IN (");
                    java.util.Collection<?> items = (java.util.Collection<?>) p.value();
                    for (int j = 0; j < items.size(); j++) {
                        if (j > 0) {
                            sb.append(", ");
                        }
                        sb.append('?');
                    }
                    sb.append(')');
                    for (Object item : items) {
                        bindings.add(item);
                    }
                }
                case COVERS, SORT_KEY -> throw new IllegalStateException(
                        "op not renderable on sql face: " + p.op());
            }
            if (p.op() != StructQuerySpec.Op.IN && p.op() != StructQuerySpec.Op.NIN) {
                bindings.add(p.value());
            }
        }
    }

    /** 聚合表达式（逐字搬运 aggExpression）。 */
    private String aggExpression(SchemaCatalog catalog, LogicalPlan.Aggregate agg) {
        if (agg.field() == null) {
            return "COUNT(*)";
        }
        var fs = catalog.field(agg.field());
        if (fs == null || fs.column() == null) {
            throw new IllegalStateException(
                    "compile-face aggregate whitelist reject: " + agg.field());
        }
        return agg.func().name() + "(" + fs.column() + ")";
    }

    /** HAVING 比较符（逐字搬运 comparisonOp）。 */
    private static String comparisonOp(StructQuerySpec.Op op) {
        return switch (op) {
            case GT -> ">";
            case GTE -> ">=";
            case LT -> "<";
            case LTE -> "<=";
            case EQ -> "=";
            default -> throw new IllegalStateException("having op not renderable: " + op);
        };
    }

    /** 排序描述面（PhysicalPlan.ordering；供审计/审计日志展示）。 */
    private static String orderingOf(LogicalPlan plan) {
        LogicalPlan cur = plan;
        while (!(cur instanceof LogicalPlan.Scan)) {
            if (cur instanceof LogicalPlan.Sort sort) {
                return sort.keys().toString();
            }
            cur = LogicalPlan.unwrap(cur);
        }
        return "";
    }
}
