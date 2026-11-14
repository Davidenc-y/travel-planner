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
 * <p>固定模板（02 §五 D9a 逐字）：{@code SELECT a.id, m.rating, m.ticket_price,
 * m.free_entry, m.open_hours FROM t_attraction a JOIN t_attraction_metric m
 * ON m.attraction_id=a.id WHERE <白名单条件片段> ORDER BY <白名单排序列> LIMIT ?}。
 * supports=只读源可用（D8 provider 只读源非 null；缺配=false → D6 择优落到 InMemory）。
 * 执行=调用方（D6 sqlFn/D9c 接线）经 {@link ReadOnlyDataSourceProvider}+JdbcTemplate
 * 以绑定参数表执行。</p>
 */
public class SqlTemplateCompiler implements SpecCompiler {

    public static final String NAME = "sql";

    /** 固定模板五列（attraction 面逐字；白名单列映射经 catalog.field().column()）。 */
    private static final String TEMPLATE_HEAD =
            "SELECT a.id, m.rating, m.ticket_price, m.free_entry, m.open_hours"
                    + " FROM t_attraction a JOIN t_attraction_metric m"
                    + " ON m.attraction_id=a.id";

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

    @Override
    public boolean supports(SchemaCatalog catalog, StructQuerySpec spec) {
        return readOnlySourceAvailable();
    }

    @Override
    public CompiledQuery compile(SchemaCatalog catalog, StructQuerySpec spec) {
        StringBuilder sql = new StringBuilder(TEMPLATE_HEAD);
        List<Object> bindings = new ArrayList<>();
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
