package com.agentic.framework.structquery.compile;

import com.agentic.framework.structquery.model.StructQueryResult;
import com.agentic.framework.structquery.model.StructQuerySpec;
import com.agentic.framework.structquery.schema.SchemaCatalog;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * CN-D7：内存编译器（ConstraintFilterEngine 六方法语义平移——框架不依赖 knowledge，
 * 语义复制非引用；双跑等价锁测试钉齐，knowledge 侧等价测试同输入逐字段断言）。
 *
 * <p>语义平移对照（逐字）：
 * <li>GTE/LTE 数值（BigDecimal compareTo≥0/≤0；null 值=过滤，评分面诚实降级同构）</li>
 * <li>LTE on 价格列：freeEntry==1 的行值业务面已折算 0（KnowledgeRetrievalService 同构）</li>
 * <li>EQ：equals（freeOnly 面=free_entry EQ 1）</li>
 * <li>COVERS：open_hours 文本（"HH:mm-HH:mm"）+ value="after,before" 访问窗——
 *     HH:mm 同格式字典序=时间序（零依赖面；open ≤ after && close ≥ before 覆盖判定；
 *     文本不可解析=过滤=诚实降级同构）</li>
 * <li>SORT_KEY/sortBy：rating 降序（null 尾置）+ticket_price 升序（freeEntry 折算面同构）</li>
 * <li>空 spec 谓词=E-171 禁全表扫（validator 上游已拦；本方法防御面直返原样）</li></p>
 *
 * <p>并存定性（02 复审声明）：ConstraintFilterEngine 继续 serves RagController 后置面
 * （既有消费者不动），本类 serves structquery 引擎执行面——两个消费面、一套语义、
 * 等价锁钉齐；未来收敛=controller 面改调框架编译器（下批候选）。</p>
 */
public class InMemoryCompiler implements SpecCompiler {

    public static final String NAME = "inMemory";

    @Override
    public boolean supports(SchemaCatalog catalog, StructQuerySpec spec) {
        return true; // 内存面恒支持（择优面让位末位 SQL 编译器=D6 优先级序）
    }

    @Override
    public CompiledQuery compile(SchemaCatalog catalog, StructQuerySpec spec) {
        return CompiledQuery.inMemory();
    }

    /** 内存过滤执行面（QueryExecutor inMemoryFn 供给；行 fields 键=物理列名）。 */
    public List<StructQueryResult.Row> apply(StructQuerySpec spec, SchemaCatalog catalog,
                                             List<StructQueryResult.Row> rows) {
        if (spec == null) {
            return rows;
        }
        List<StructQueryResult.Row> out = new ArrayList<>(rows);
        for (StructQuerySpec.Predicate p : spec.predicates()) {
            var fs = catalog == null ? null : catalog.field(p.field());
            String column = fs != null && fs.column() != null ? fs.column() : p.field();
            out = applyPredicate(out, column, p.op(), p.value());
        }
        if (spec.sortBy() != null) {
            var fs = catalog == null ? null : catalog.field(spec.sortBy());
            String column = fs != null && fs.column() != null ? fs.column() : spec.sortBy();
            // CO-C3b：排序方向声明化（FieldDef.sortDirection；缺省 desc=rating 现行为；
            // ticket_price 现升序由 yml 声明 sort-direction: asc 承载=码内分派字面量退役）
            String direction = fs != null && fs.sortDirection() != null
                    ? fs.sortDirection() : "desc";
            if ("asc".equalsIgnoreCase(direction)) {
                out = sortByPriceAsc(out, column);
            } else {
                out = sortByDesc(out, column);
            }
        }
        return out;
    }

    private List<StructQueryResult.Row> applyPredicate(List<StructQueryResult.Row> rows,
                                                       String column, StructQuerySpec.Op op,
                                                       Object value) {
        List<StructQueryResult.Row> out = new ArrayList<>();
        for (StructQueryResult.Row r : rows) {
            Object v = r.fields() == null ? null : r.fields().get(column);
            boolean keep = switch (op) {
                case GTE -> gteKeep(v, value);
                case LTE -> lteKeep(v, value);
                case EQ -> v != null && v.toString().equals(String.valueOf(value));
                case COVERS -> coversKeep(v, value);
                case SORT_KEY -> true; // 非过滤算子（排序面走 sortBy）
            };
            if (keep) {
                out.add(r);
            }
        }
        return out;
    }

    /** GTE：null 值=过滤（评分面诚实降级同构）；数值 compareTo≥0 保留。 */
    private boolean gteKeep(Object v, Object threshold) {
        BigDecimal val = toBigDecimal(v);
        BigDecimal th = toBigDecimal(threshold);
        if (val == null || th == null) {
            return false;
        }
        return val.compareTo(th) >= 0;
    }

    /** LTE：null 值=过滤；数值 compareTo≤0 保留。 */
    private boolean lteKeep(Object v, Object threshold) {
        BigDecimal val = toBigDecimal(v);
        BigDecimal th = toBigDecimal(threshold);
        if (val == null || th == null) {
            return false;
        }
        return val.compareTo(th) <= 0;
    }

    /** COVERS：open_hours 文本 "HH:mm-HH:mm" × value "after,before" 访问窗覆盖判定。 */
    private boolean coversKeep(Object v, Object window) {
        String text = v == null ? "" : v.toString().trim();
        int sep = text.indexOf('-');
        if (sep <= 0) {
            return false; // 不可解析=过滤（诚实降级同构）
        }
        String open = text.substring(0, sep).trim();
        String close = text.substring(sep + 1).trim();
        String win = window == null ? "" : window.toString().trim();
        int wsep = win.indexOf(',');
        if (wsep <= 0) {
            return false;
        }
        String after = win.substring(0, wsep).trim();
        String before = win.substring(wsep + 1).trim();
        // HH:mm 同格式字典序=时间序；open ≤ after && close ≥ before
        return (after.isEmpty() || open.compareTo(after) <= 0)
                && (before.isEmpty() || close.compareTo(before) >= 0);
    }

    private BigDecimal toBigDecimal(Object v) {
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

    /** 降序（null 尾置——sortByRatingDesc 逐字）。 */
    private List<StructQueryResult.Row> sortByDesc(List<StructQueryResult.Row> rows, String column) {
        List<StructQueryResult.Row> out = new ArrayList<>(rows);
        Map<StructQueryResult.Row, BigDecimal> cache = new LinkedHashMap<>();
        for (StructQueryResult.Row r : out) {
            cache.put(r, toBigDecimal(r.fields() == null ? null : r.fields().get(column)));
        }
        out.sort((a, b) -> {
            BigDecimal ra = cache.get(a);
            BigDecimal rb = cache.get(b);
            if (ra == null && rb == null) return 0;
            if (ra == null) return 1;
            if (rb == null) return -1;
            return rb.compareTo(ra);
        });
        return out;
    }

    /** 升序（freeEntry 折算面=业务行值已含 0 折算；null 按 0——sortByTicketPrice 同构）。 */
    private List<StructQueryResult.Row> sortByPriceAsc(List<StructQueryResult.Row> rows, String column) {
        List<StructQueryResult.Row> out = new ArrayList<>(rows);
        Map<StructQueryResult.Row, BigDecimal> cache = new LinkedHashMap<>();
        for (StructQueryResult.Row r : out) {
            BigDecimal v = toBigDecimal(r.fields() == null ? null : r.fields().get(column));
            cache.put(r, v == null ? BigDecimal.ZERO : v);
        }
        out.sort((a, b) -> cache.get(a).compareTo(cache.get(b)));
        return out;
    }
}
