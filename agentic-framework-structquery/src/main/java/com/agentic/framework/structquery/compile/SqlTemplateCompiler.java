package com.agentic.framework.structquery.compile;

import com.agentic.framework.structquery.exec.ReadOnlyDataSourceProvider;
import com.agentic.framework.structquery.model.StructQuerySpec;
import com.agentic.framework.structquery.schema.SchemaCatalog;

import java.util.ArrayList;
import java.util.List;

import javax.sql.DataSource;

/**
 * CN-D9a：SQL 模板编译器（E-171 逐字落地）——固定模板 + 白名单列名 + 值全 {@code ?}
 * 占位绑定；**无任何字符串拼接用户输入面**（列名来自 SchemaCatalog 白名单
 * FieldSpec.column，值全走绑定参数表；jsqlparser 不引入=E-171 立法）。
 *
 * <p>模板头=声明组装（CO-C3b：{@code SELECT <catalog.selectColumns()> FROM
 * <catalog.tableFromJoin()> WHERE <白名单条件片段> ORDER BY <白名单排序列> LIMIT ?}——
 * 框架零业务表/列字面量，声明载体=业务 yml schema 块）。
 * supports=四重收缩（只读源+声明齐+谓词无 COVERS+谓词无 distance_km，方法 javadoc 披露；
 * 缺一=false → D6 择优落 InMemory/ES 面）。
 * 执行=调用方（D6 sqlFn/D9c 接线）经 {@link ReadOnlyDataSourceProvider}+JdbcTemplate
 * 以绑定参数表执行。</p>
 */
public class SqlTemplateCompiler implements SpecCompiler {

    public static final String NAME = "sql";

    /** CO-C3b：模板头外置——SELECT 列/FROM-JOIN 段全由 catalog 声明组装（C3a yml 载体；
     *  原硬编码 TEMPLATE_HEAD 退役=框架模块零业务字面量）。 */
    private static final String TEMPLATE_TAIL = " LIMIT ?";

    private static final int DEFAULT_TOP_N = 10;

    /** CV-C4b：SQL 面已实现过滤算子集（EQ/NEQ/GT/LT/GTE/LTE/IN/NIN 可渲染；COVERS/SORT_KEY
     *  非本面〔covers=InMemory/ES 承载〕；E-176 支持=可渲染）。 */
    private static final java.util.Set<StructQuerySpec.Op> SQL_RENDER_OPS =
            java.util.Set.of(StructQuerySpec.Op.EQ, StructQuerySpec.Op.NEQ,
                    StructQuerySpec.Op.GT, StructQuerySpec.Op.LT,
                    StructQuerySpec.Op.GTE, StructQuerySpec.Op.LTE,
                    StructQuerySpec.Op.IN, StructQuerySpec.Op.NIN);

    private final ReadOnlyDataSourceProvider provider;

    public SqlTemplateCompiler(ReadOnlyDataSourceProvider provider) {
        this.provider = provider;
    }

    /** 只读源可用（缺配=null → false，D6 择优落 InMemory=非 SQL 面 fail-closed）。 */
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

    /** CO-C3b：supports 四重收缩——①只读源在场②声明齐（selectColumns/tableFromJoin 缺空=
     *  SQL 面不可用，C3a 声明载体）③谓词无 COVERS（值"after,before"双值形态与单占位 BETWEEN
     *  不兼容——InMemory/ES 面承载）④谓词无 distance_km（haversine 未实现=CP 批 U7 前置，
     *  yml 占位列非真列）。E-176：supports=true 的产物必有执行通道（sql 槽 D6/D9c 接线）。 */
    @Override
    public boolean supports(SchemaCatalog catalog, StructQuerySpec spec) {
        if (!readOnlySourceAvailable()) {
            return false;
        }
        if (catalog == null || catalog.selectColumns().isEmpty()
                || catalog.tableFromJoin() == null || catalog.tableFromJoin().isBlank()) {
            return false;
        }
        // CV-C2（op1）：距离短路删除——距离仅当 catalog.geo() 声明时支持（fail-closed）；
        // 谓词检查（算子集/sqlOnly）对所有 spec 执行（不再被距离短路绕过）
        List<StructQuerySpec.Predicate> predicates = spec.predicates() == null
                ? List.of() : spec.predicates();
        if (spec.distance() != null && catalog.geo() == null) {
            return false; // 无 geo 声明=距离不可编译
        }
        // CV-C4b：聚合面组合收缩（ORDER BY agg_value 单源——distance/sortBy 与聚合互斥=模板面）
        if (spec.aggregate() != null && (spec.distance() != null || spec.sortBy() != null)) {
            return false;
        }
        for (StructQuerySpec.Predicate p : predicates) {
            // CV-C4a：SQL 渲染算子集守卫（COVERS 判据并入集合=单源；集合外一律 false
            // =E-176 支持=可渲染）
            if (!SQL_RENDER_OPS.contains(p.op())) {
                return false;
            }
            // CQ-E4："distance_km" 字面量退役——声明位判据（SchemaCatalog.FieldSpec.sqlOnly()
            // 组件；行为等价=distance_km 是唯一 sqlOnly 字段仍拒）。U7 haversine 模板落地时
            // 此判据翻转为模板支持判定（sqlOnly 字段获 SQL 模板承载即不再拒）。
            var fs = catalog.field(p.field());
            if (fs != null && fs.sqlOnly()) {
                return false;
            }
        }
        return true;
    }

    @Override
    public CompiledQuery compile(SchemaCatalog catalog, StructQuerySpec spec) {
        if (catalog == null) {
            throw new IllegalStateException("compile-face catalog required (declared head assembly)");
        }
        // CV-C2（op2）：内层 body + 距离派生表结构（HAVING 无 GROUP BY 方言行为退役——
        // 半径过滤走派生表 WHERE；ORDER BY col dir 方向化〔dir=spec.sortDesc 缺省 FieldSpec 声明〕）
        // CV-C4b：聚合面分流（distance/sortBy 组合=supports 已拒；直调防御同律 fail-closed——
        // 聚合模板 ORDER BY agg_value 单源，与 col 排序面互斥）
        if (spec.aggregate() != null) {
            if (spec.distance() != null || spec.sortBy() != null) {
                throw new IllegalStateException(
                        "aggregate face excludes distance/sortBy (fail-closed)");
            }
            return compileAggregate(catalog, spec, spec.aggregate());
        }
        StringBuilder body = new StringBuilder("SELECT ")
                .append(String.join(", ", catalog.selectColumns()));
        List<Object> bindings = new ArrayList<>();
        StructQuerySpec.DistanceClause dist = spec.distance();
        com.agentic.framework.structquery.schema.SchemaCatalog.GeoSpec geo =
                dist != null ? catalog.geo() : null;
        if (dist != null && geo == null) {
            throw new IllegalStateException(
                    "distance face requires catalog.geo (lat/lng column declaration; fail-closed)");
        }
        if (dist != null) {
            body.append(", ROUND(6371 * 2 * ASIN(SQRT(POW(SIN((RADIANS(?) - RADIANS(")
                    .append(geo.latColumn()).append(")) / 2), 2) + COS(RADIANS(")
                    .append(geo.latColumn()).append(")) * COS(RADIANS(?)) * POW(SIN((RADIANS(?) - RADIANS(")
                    .append(geo.lngColumn()).append(")) / 2), 2))), 3) AS distance_km");
            bindings.add(dist.refLat());
            bindings.add(dist.refLat());
            bindings.add(dist.refLng());
        }
        body.append(" FROM ").append(catalog.tableFromJoin());
        // CV-C4b：WHERE 面单源（(mand AND 链) ∨ OR 组时各组括号包裹 OR 连；无组=既有裸 AND 链形不变）
        String where = whereClause(catalog, spec, bindings);
        if (!where.isEmpty()) {
            body.append(where);
        }
        // ORDER BY col dir（方向化：spec.sortDesc 显式 > FieldSpec.sortDirection 缺省）
        if (spec.sortBy() != null) {
            var fs = catalog.field(spec.sortBy());
            if (fs == null || fs.column() == null) {
                throw new IllegalStateException(
                        "compile-face sort whitelist reject: " + spec.sortBy());
            }
            boolean desc = spec.sortDesc() == null
                    ? !"asc".equalsIgnoreCase(fs.sortDirection())
                    : spec.sortDesc();
            body.append(" ORDER BY (").append(fs.column()).append(" IS NULL), ").append(fs.column()).append(desc ? " DESC" : " ASC"); // CY-C1：缺失值（NULL）不参与排名
        }
        int limit = 1 + (spec.topN() != null ? spec.topN()
                : Math.min(DEFAULT_TOP_N, catalog.maxTopN()));
        // CX-C3 审计修正：多取一行哨兵——执行器据此判定截断（与 SqlJdbcCompiler 无后过滤面同形）
        String sql;
        if (dist == null) {
            sql = body + " LIMIT ?";
            bindings.add(limit);
        } else {
            // 半径过滤走派生表 WHERE（不依赖 HAVING 无 GROUP BY 的方言行为）；
            // sortBy 冲突已由校验器拒（sort_conflict）——distance.sortByDistance 独占排序面
            sql = "SELECT * FROM (" + body + ") t WHERE t.distance_km <= ?"
                    + (dist.sortByDistance() ? " ORDER BY t.distance_km ASC" : "")
                    + " LIMIT ?";
            bindings.add(dist.radiusKm());
            bindings.add(limit);
        }
        return new CompiledQuery(sql, List.copyOf(bindings));
    }

    /** CV-C4b：WHERE 面——无 OR 组=既有裸 AND 链形（字节不变）；有 OR 组=
     *  {@code (mand…) OR (g1…) OR (g2…)} 各组括号包裹（mandatory 空时不产空括号组）。 */
    private String whereClause(SchemaCatalog catalog, StructQuerySpec spec, List<Object> bindings) {
        List<StructQuerySpec.Predicate> predicates = spec.predicates() == null
                ? List.of() : spec.predicates();
        List<List<StructQuerySpec.Predicate>> orGroups = spec.orGroups();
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
        for (List<StructQuerySpec.Predicate> group : orGroups) {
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

    /** 谓词 AND 链拼接（白名单防御=validator 上游已拦+E-171 纵深；IN/NIN 逐项占位绑定）。 */
    private void appendPredicateChain(SchemaCatalog catalog, List<StructQuerySpec.Predicate> preds,
                                      StringBuilder sb, List<Object> bindings) {
        for (int i = 0; i < preds.size(); i++) {
            StructQuerySpec.Predicate p = preds.get(i);
            var fs = catalog.field(p.field());
            if (fs == null || fs.column() == null) {
                // validator 上游已拦；编译面防御（白名单外列不拼——E-171 防御纵深）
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

    /** CV-C4b：聚合面——{@code SELECT [groupByCol,] AGG(col) AS agg_value, COUNT(*) AS agg_count
     *  FROM … WHERE … GROUP BY g [HAVING AGG op ?] [ORDER BY agg_value dir] LIMIT ?}
     *  （无 groupBy 纯聚合不写 GROUP BY/HAVING/ORDER BY；ORDER BY 恒带方向，缺省 DESC）。 */
    private CompiledQuery compileAggregate(SchemaCatalog catalog, StructQuerySpec spec,
                                           StructQuerySpec.Aggregate agg) {
        StringBuilder body = new StringBuilder("SELECT ");
        List<Object> bindings = new ArrayList<>();
        if (agg.groupBy() != null) {
            var gfs = catalog.field(agg.groupBy());
            if (gfs == null || gfs.column() == null) {
                throw new IllegalStateException(
                        "compile-face groupBy whitelist reject: " + agg.groupBy());
            }
            body.append(gfs.column()).append(", ");
        }
        body.append(aggExpression(catalog, agg))
                .append(" AS agg_value, COUNT(*) AS agg_count")
                .append(" FROM ").append(catalog.tableFromJoin());
        String where = whereClause(catalog, spec, bindings);
        if (!where.isEmpty()) {
            body.append(where);
        }
        if (agg.groupBy() != null) {
            body.append(" GROUP BY ").append(catalog.field(agg.groupBy()).column());
            if (agg.havingOp() != null) {
                body.append(" HAVING ").append(aggExpression(catalog, agg))
                        .append(' ').append(comparisonOp(agg.havingOp())).append(" ?");
                bindings.add(agg.havingValue());
            }
            boolean desc = spec.sortDesc() == null || spec.sortDesc();
            body.append(" ORDER BY agg_value ").append(desc ? "DESC" : "ASC");
        }
        int limit = 1 + (spec.topN() != null ? spec.topN()
                : Math.min(DEFAULT_TOP_N, catalog.maxTopN()));
        // CX-C3 审计修正：多取一行哨兵——执行器据此判定截断（与 SqlJdbcCompiler 无后过滤面同形）
        String sql = body + " LIMIT ?";
        bindings.add(limit);
        return new CompiledQuery(sql, List.copyOf(bindings));
    }

    /** 聚合表达式（field=null=COUNT(*) 面；col 全名=白名单 FieldSpec.column）。 */
    private String aggExpression(SchemaCatalog catalog, StructQuerySpec.Aggregate agg) {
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

    /** HAVING 比较符（validator having 五集 {GT,GTE,LT,LTE,EQ}；集合外=防御拒绝）。 */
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
}
