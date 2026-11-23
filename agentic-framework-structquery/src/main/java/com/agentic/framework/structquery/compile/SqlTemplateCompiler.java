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
        // CT-F3④：DistanceClause=模板承载面（supports 不再拒；谓词面 sqlOnly 拒绝保持=CQ-E4
        // 声明位判据：distance_km 谓词形仍拒——distance 走 spec 级一等公民 DistanceClause）
        if (spec.distance() != null) {
            return true;
        }
        List<StructQuerySpec.Predicate> predicates = spec.predicates() == null
                ? List.of() : spec.predicates();
        for (StructQuerySpec.Predicate p : predicates) {
            if (p.op() == StructQuerySpec.Op.COVERS) {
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
        StringBuilder sql = new StringBuilder("SELECT ")
                .append(String.join(", ", catalog.selectColumns()));
        List<Object> bindings = new ArrayList<>();
        // CT-F3②：haversine 计算列（a.lat/a.lng=t_attraction 坐标列〔join 头 a 别名〕；
        // 公式常数入模板字面；绑定序=refLat,refLng,refLat〔SELECT 面〕→谓词值→radius→LIMIT）
        StructQuerySpec.DistanceClause dist = spec.distance();
        if (dist != null) {
            sql.append(", ROUND(6371 * 2 * ASIN(SQRT(POW(SIN((RADIANS(?) - RADIANS(a.lat)) / 2), 2)"
                    + " + COS(RADIANS(a.lat)) * COS(RADIANS(?)) * POW(SIN((RADIANS(?) - RADIANS(a.lng)) / 2), 2))), 3)"
                    + " AS distance_km");
            bindings.add(dist.refLat());
            bindings.add(dist.refLat());
            bindings.add(dist.refLng());
        }
        sql.append(" FROM ").append(catalog.tableFromJoin());
        List<StructQuerySpec.Predicate> predicates = spec.predicates() == null
                ? List.of() : spec.predicates();
        if (!predicates.isEmpty()) {
            sql.append(" WHERE ");
            for (int i = 0; i < predicates.size(); i++) {
                StructQuerySpec.Predicate p = predicates.get(i);
                var fs = catalog == null ? null : catalog.field(p.field());
                if (fs == null || fs.column() == null) {
                    // validator 上游已拦；编译面防御（白名单外列不拼——E-171 防御纵深）
                    throw new IllegalStateException(
                            "compile-face whitelist reject: " + p.field());
                }
                if (i > 0) {
                    sql.append(" AND ");
                }
                sql.append(fs.column()).append(' ').append(sqlOp(p.op())).append(" ?");
                bindings.add(p.value());
            }
        }
        if (spec.sortBy() != null) {
            var fs = catalog == null ? null : catalog.field(spec.sortBy());
            if (fs == null || fs.column() == null) {
                throw new IllegalStateException(
                        "compile-face sort whitelist reject: " + spec.sortBy());
            }
            sql.append(" ORDER BY ").append(fs.column());
        }
        // CT-F3②：HAVING distance_km <= ?（MySQL 计算列别名引用；E-171 禁全表扫=半径过滤为有效谓词）
        if (dist != null) {
            sql.append(" HAVING distance_km <= ?");
            bindings.add(dist.radiusKm());
            if (dist.sortByDistance()) {
                sql.append(" ORDER BY distance_km ASC");
            }
        }
        int limit = spec.topN() != null ? spec.topN()
                : (catalog != null ? Math.min(DEFAULT_TOP_N, catalog.maxTopN()) : DEFAULT_TOP_N);
        sql.append(TEMPLATE_TAIL);
        bindings.add(limit);
        return new CompiledQuery(sql.toString(), List.copyOf(bindings));
    }

    /** Op→SQL 比较符（白名单五 op 逐一映射；SORT_KEY 非过滤 op=编译面防御拒绝）。 */
    private static String sqlOp(StructQuerySpec.Op op) {
        return switch (op) {
            case EQ -> "=";
            case GTE -> ">=";
            case LTE -> "<=";
            case COVERS -> "BETWEEN"; // 值=闭区间绑定（业务面 value 形态约束）
            case SORT_KEY -> throw new IllegalStateException("SORT_KEY is not a filter op");
        };
    }
}
