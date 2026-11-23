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
 * <li>LTE on 价格列：宿主折算面已归零的行值同构（折算语义由宿主持有）</li>
 * <li>EQ：equals（freeOnly 面=结构化字段示例 EQ 1）</li>
 * <li>COVERS：结构化字段示例文本（"HH:mm-HH:mm"）+ value="after,before" 访问窗——
 *     HH:mm 同格式字典序=时间序（零依赖面；open ≤ after && close ≥ before 覆盖判定；
 *     文本不可解析=过滤=诚实降级同构）</li>
 * <li>SORT_KEY/sortBy：结构化字段示例降序（null 尾置）+次字段升序（折算面同构）</li>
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

    /** 内存过滤执行面（QueryExecutor inMemoryFn 供给；行 fields 键=物理列名）。
     *  CT-F3⑥：distance 面条件化——仅对含坐标行集（fields 携带 m.lat/m.lng）执行半径过滤+
     *  距离排序；检索行集无坐标（ES mapping 零 lat/lng 实锚）=距离面跳过（不可比=非静默丢弃，
     *  与 F2 shadow 豁免同律披露）。 */
    public List<StructQueryResult.Row> apply(StructQuerySpec spec, SchemaCatalog catalog,
                                             List<StructQueryResult.Row> rows) {
        if (spec == null) {
            return rows;
        }
        List<StructQueryResult.Row> out = new ArrayList<>(rows);
        StructQuerySpec.DistanceClause dist = spec.distance();
        if (dist != null) {
            boolean coordinatesPresent = rows.stream().anyMatch(r ->
                    r.fields() != null && r.fields().containsKey("m.lat") && r.fields().containsKey("m.lng"));
            if (coordinatesPresent) {
                out = applyDistance(out, dist);
            }
            // 无坐标行集=距离面跳过（条件化语义；排序面 sortByDistance 仅在有坐标面生效）
            spec = dist.sortByDistance() && coordinatesPresent
                    ? new StructQuerySpec(spec.predicates(), spec.topN(), "distance_km", dist)
                    : new StructQuerySpec(spec.predicates(), spec.topN(), spec.sortBy(), dist);
            if (dist.sortByDistance() && coordinatesPresent) {
                spec = new StructQuerySpec(spec.predicates(), spec.topN(), null, dist); // sortBy=distance_km 走专面，不落通用排序
            }
        }
        for (StructQuerySpec.Predicate p : spec.predicates()) {
            var fs = catalog == null ? null : catalog.field(p.field());
            String column = fs != null && fs.column() != null ? fs.column() : p.field();
            out = applyPredicate(out, column, p.op(), p.value());
        }
        if (spec.sortBy() != null && !"distance_km".equals(spec.sortBy())) {
            var fs = catalog == null ? null : catalog.field(spec.sortBy());
            String column = fs != null && fs.column() != null ? fs.column() : spec.sortBy();
            // CO-C3b：排序方向声明化（FieldDef.sortDirection；缺省 desc=结构化字段示例缺省行为；
            // 升序面由 yml 声明 sort-direction: asc 承载=码内分派字面量退役）
            String direction = fs != null && fs.sortDirection() != null
                    ? fs.sortDirection() : "desc";
            if ("asc".equalsIgnoreCase(direction)) {
                out = sortByNumericAsc(out, column);
            } else {
                out = sortByDesc(out, column);
            }
        }
        return out;
    }

    /** CT-F3⑥：内存面距离（fields 键 m.lat/m.lng；半径过滤+haversine 升序；数值=模板公式同源）。 */
    private List<StructQueryResult.Row> applyDistance(List<StructQueryResult.Row> rows,
                                                      StructQuerySpec.DistanceClause dist) {
        List<StructQueryResult.Row> kept = new ArrayList<>();
        for (StructQueryResult.Row r : rows) {
            Object lat = r.fields().get("m.lat");
            Object lng = r.fields().get("m.lng");
            if (!(lat instanceof Number ln) || !(lng instanceof Number gn)) {
                continue; // 行面坐标缺失=半径语义不可判=过滤（诚实降级同构）
            }
            double km = dist.haversineKm(ln.doubleValue(), gn.doubleValue());
            if (km <= dist.radiusKm()) {
                kept.add(r);
            }
        }
        if (dist.sortByDistance()) {
            kept.sort(java.util.Comparator.comparingDouble(r -> {
                Object lat = r.fields().get("m.lat");
                Object lng = r.fields().get("m.lng");
                return dist.haversineKm(((Number) lat).doubleValue(), ((Number) lng).doubleValue());
            }));
        }
        return kept;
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

    /** COVERS：结构化字段示例文本 "HH:mm-HH:mm" × value "after,before" 访问窗覆盖判定。 */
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

    /** 降序（null 尾置——既有排序方法逐字）。 */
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

    /** 升序（宿主折算面同构=业务行值已含 0 折算；null 按 0）。 */
    private List<StructQueryResult.Row> sortByNumericAsc(List<StructQueryResult.Row> rows, String column) {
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
