package com.agentic.framework.structquery.compile;

import com.agentic.framework.structquery.model.StructQueryResult;
import com.agentic.framework.structquery.model.StructQuerySpec;
import com.agentic.framework.structquery.schema.SchemaCatalog;
import com.agentic.framework.structquery.exec.TimeRanges;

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

    /** CV-C4b：内存面已实现过滤算子集（全算子承接=与 SQL 面渲染集差集仅 COVERS/SORT_KEY）。 */
    private static final java.util.Set<StructQuerySpec.Op> INMEMORY_RENDER_OPS =
            java.util.Set.of(StructQuerySpec.Op.EQ, StructQuerySpec.Op.NEQ,
                    StructQuerySpec.Op.GT, StructQuerySpec.Op.LT,
                    StructQuerySpec.Op.GTE, StructQuerySpec.Op.LTE,
                    StructQuerySpec.Op.IN, StructQuerySpec.Op.NIN,
                    StructQuerySpec.Op.COVERS, StructQuerySpec.Op.SORT_KEY);

    @Override
    public boolean supports(SchemaCatalog catalog, StructQuerySpec spec) {
        // CV-C4b：算子集+OR 组+聚合承接；聚合排除 distance/sortBy 组合（ORDER BY agg_value
        // 单源面，与 SQL 面同律）；集合外=supports false（E-176 支持=可执行）
        if (spec.aggregate() != null && (spec.distance() != null || spec.sortBy() != null)) {
            return false;
        }
        if (spec.predicates() != null) {
            for (StructQuerySpec.Predicate p : spec.predicates()) {
                if (!INMEMORY_RENDER_OPS.contains(p.op())) {
                    return false;
                }
            }
        }
        if (spec.orGroups() != null) {
            for (List<StructQuerySpec.Predicate> group : spec.orGroups()) {
                for (StructQuerySpec.Predicate p : group) {
                    if (!INMEMORY_RENDER_OPS.contains(p.op())) {
                        return false;
                    }
                }
            }
        }
        return true; // 集合内恒支持（择优面让位末位 SQL 编译器=D6 优先级序）
    }

    @Override
    public CompiledQuery compile(SchemaCatalog catalog, StructQuerySpec spec) {
        return CompiledQuery.inMemory();
    }

    /** 内存过滤执行面（QueryExecutor inMemoryFn 供给；行 fields 键=物理列名）。
     *  CT-F3⑥：distance 面条件化——仅对含坐标行集（fields 携带 catalog.geo 声明的坐标列）执行半径过滤+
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
                    hasGeoCols(r, catalog));
            if (coordinatesPresent) {
                out = applyDistance(out, dist, catalog);
            }
            // 无坐标行集=距离面跳过（条件化语义；排序面 sortByDistance 仅在有坐标面生效）
            spec = dist.sortByDistance() && coordinatesPresent
                    ? new StructQuerySpec(spec.predicates(), spec.topN(), "distance_km", dist)
                    : new StructQuerySpec(spec.predicates(), spec.topN(), spec.sortBy(), dist);
            if (dist.sortByDistance() && coordinatesPresent) {
                spec = new StructQuerySpec(spec.predicates(), spec.topN(), null, dist); // sortBy=distance_km 走专面，不落通用排序
            }
        }
        // CV-C4b：聚合面=终局面（distance/sortBy 组合=supports 已拒；过滤面在聚合内先行）
        if (spec.aggregate() != null) {
            return applyAggregate(spec, catalog, out);
        }
        List<StructQuerySpec.Predicate> predicates = spec.predicates() == null
                ? List.of() : spec.predicates();
        List<List<StructQuerySpec.Predicate>> orGroups = spec.orGroups();
        if (orGroups != null && !orGroups.isEmpty()) {
            // CV-C4b：OR 组面——keep = mandatory 链全过 ∨ 任一组全过（组内 AND；SQL 括号组同构）
            List<StructQueryResult.Row> kept = new ArrayList<>();
            for (StructQueryResult.Row r : out) {
                if (matchesAll(predicates, r, catalog)
                        || orGroups.stream().anyMatch(g -> matchesAll(g, r, catalog))) {
                    kept.add(r);
                }
            }
            out = kept;
        } else {
            for (StructQuerySpec.Predicate p : predicates) {
                var fs = catalog == null ? null : catalog.field(p.field());
                String column = fs != null && fs.column() != null ? fs.column() : p.field();
                out = applyPredicate(out, column, p.op(), p.value(), fs == null ? null : fs.postFilter());
            }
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

    /** CT-F3⑥：内存面距离（fields 键=catalog.geo 声明坐标列；半径过滤+haversine 升序；数值=模板公式同源）。 */
    private List<StructQueryResult.Row> applyDistance(List<StructQueryResult.Row> rows,
                                                      StructQuerySpec.DistanceClause dist,
                                                      SchemaCatalog catalog) {
        List<StructQueryResult.Row> kept = new ArrayList<>();
        for (StructQueryResult.Row r : rows) {
            Object lat = r.fields().get(latCol(catalog));
            Object lng = r.fields().get(lngCol(catalog));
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
                Object lat = r.fields().get(latCol(catalog));
                Object lng = r.fields().get(lngCol(catalog));
                return dist.haversineKm(((Number) lat).doubleValue(), ((Number) lng).doubleValue());
            }));
        }
        return kept;
    }

    private List<StructQueryResult.Row> applyPredicate(List<StructQueryResult.Row> rows,
                                                       String column, StructQuerySpec.Op op,
                                                       Object value,
                                                       SchemaCatalog.FieldSpec.PostFilterSpec pf) {
        List<StructQueryResult.Row> out = new ArrayList<>();
        for (StructQueryResult.Row r : rows) {
            Object v = r.fields() == null ? null : r.fields().get(column);
            boolean keep = switch (op) {
                case EQ -> v != null && v.toString().equals(String.valueOf(value));
                case NEQ -> v != null && !v.toString().equals(String.valueOf(value)); // SQL NULL<>x=NULL 同构=null 滤除
                case GT -> gtKeep(v, value);
                case LT -> ltKeep(v, value);
                case GTE -> gteKeep(v, value);
                case LTE -> lteKeep(v, value);
                case IN -> inKeep(v, value, true);
                case NIN -> inKeep(v, value, false);
                case COVERS -> coversKeep(v, value, pf);   // CX-C1：单源委托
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

    /** CV-C4b：GT——null=过滤；数值 compareTo&gt;0 保留（SQL 语义同构）。 */
    private boolean gtKeep(Object v, Object threshold) {
        BigDecimal val = toBigDecimal(v);
        BigDecimal th = toBigDecimal(threshold);
        if (val == null || th == null) {
            return false;
        }
        return val.compareTo(th) > 0;
    }

    /** CV-C4b：LT——null=过滤；数值 compareTo&lt;0 保留（SQL 语义同构）。 */
    private boolean ltKeep(Object v, Object threshold) {
        BigDecimal val = toBigDecimal(v);
        BigDecimal th = toBigDecimal(threshold);
        if (val == null || th == null) {
            return false;
        }
        return val.compareTo(th) < 0;
    }

    /** CV-C4b：IN/NIN——SQL 三值逻辑同构（IN 命中=保留；null 行值两向皆滤除〔NULL IN/NOT IN
     *  → NULL〕；成员判定=String.valueOf 同形比对与绑定面字面同形；畸形值=过滤〔validator 上游已拦〕）。 */
    private boolean inKeep(Object v, Object value, boolean positive) {
        if (!(value instanceof java.util.Collection<?> coll) || coll.isEmpty()) {
            return false;
        }
        if (v == null) {
            return false;
        }
        String vs = String.valueOf(v);
        boolean hit = coll.stream().anyMatch(i -> String.valueOf(i).equals(vs));
        return positive == hit;
    }

    /** CV-C4b：AND 链行判定（OR 组复用；列名=白名单 column 缺省字段名〔与 applyPredicate 同形〕）。 */
    private boolean matchesAll(List<StructQuerySpec.Predicate> preds, StructQueryResult.Row r,
                               SchemaCatalog catalog) {
        for (StructQuerySpec.Predicate p : preds) {
            var fs = catalog == null ? null : catalog.field(p.field());
            String column = fs != null && fs.column() != null ? fs.column() : p.field();
            Object v = r.fields() == null ? null : r.fields().get(column);
            boolean keep = switch (p.op()) {
                case EQ -> v != null && v.toString().equals(String.valueOf(p.value()));
                case NEQ -> v != null && !v.toString().equals(String.valueOf(p.value()));
                case GT -> gtKeep(v, p.value());
                case LT -> ltKeep(v, p.value());
                case GTE -> gteKeep(v, p.value());
                case LTE -> lteKeep(v, p.value());
                case IN -> inKeep(v, p.value(), true);
                case NIN -> inKeep(v, p.value(), false);
                case COVERS -> coversKeep(v, p.value(), fs == null ? null : fs.postFilter());   // CX-C1：单源委托
                case SORT_KEY -> true;
            };
            if (!keep) {
                return false;
            }
        }
        return true;
    }

    private boolean matchesAllPredicates(List<StructQuerySpec.Predicate> preds, StructQueryResult.Row r,
                                         SchemaCatalog catalog) {
        for (StructQuerySpec.Predicate p : preds) {
            var fs = catalog == null ? null : catalog.field(p.field());
            String column = fs != null && fs.column() != null ? fs.column() : p.field();
            List<StructQueryResult.Row> one = new ArrayList<>();
            one.add(r);
            if (applyPredicate(one, column, p.op(), p.value(), fs == null ? null : fs.postFilter()).isEmpty()) {
                return false;
            }
        }
        return true;
    }
    /** CV-C4b：聚合面（groupBy 分组累计+having+ORDER BY agg_value〔缺省 DESC，恒带方向〕+
     *  LIMIT；无 groupBy=纯聚合单行不排序。语义与 SQL 模板同源：COUNT(col)=非空计数/
     *  SUM·AVG·MIN·MAX=非空值累计〔全空=SQL NULL 同构 null〕/COUNT(*)=组行数；
     *  null 组键归 null 组；真 MySQL 对拍实弹归审计段）。 */
    private List<StructQueryResult.Row> applyAggregate(StructQuerySpec spec, SchemaCatalog catalog,
                                                       List<StructQueryResult.Row> rows) {
        StructQuerySpec.Aggregate agg = spec.aggregate();
        // 过滤面（零谓词=groupBy 豁免面合法）
        List<StructQueryResult.Row> filtered = new ArrayList<>(rows);
        List<StructQuerySpec.Predicate> predicates = spec.predicates() == null
                ? List.of() : spec.predicates();
        List<List<StructQuerySpec.Predicate>> orGroups = spec.orGroups();
        if (orGroups != null && !orGroups.isEmpty()) {
            // CX-C3 审计补做：聚合路径原只按 predicates 过滤，orGroups 被静默忽略（计数偏大）；
            // 与列表路径同构：keep = 必须链全过 ∨ 任一组全过（逐谓词复用 applyPredicate=含后过滤算子）
            List<StructQueryResult.Row> kept = new ArrayList<>();
            for (StructQueryResult.Row r : rows) {
                if (matchesAllPredicates(predicates, r, catalog)
                        || orGroups.stream().anyMatch(g -> matchesAllPredicates(g, r, catalog))) {
                    kept.add(r);
                }
            }
            filtered = kept;
        } else {
            for (StructQuerySpec.Predicate p : predicates) {
                var fs = catalog == null ? null : catalog.field(p.field());
                String column = fs != null && fs.column() != null ? fs.column() : p.field();
                filtered = applyPredicate(filtered, column, p.op(), p.value(), fs == null ? null : fs.postFilter());
            }
        }
        String groupCol = null;
        if (agg.groupBy() != null) {
            var gfs = catalog == null ? null : catalog.field(agg.groupBy());
            groupCol = gfs != null && gfs.column() != null ? gfs.column() : agg.groupBy();
        }
        var fsAgg = agg.field() == null || catalog == null ? null : catalog.field(agg.field());
        String aggCol = fsAgg != null && fsAgg.column() != null ? fsAgg.column() : agg.field();
        // 分组（LinkedHashMap 保序=null 组键合法）
        Map<Object, List<StructQueryResult.Row>> groups = new LinkedHashMap<>();
        for (StructQueryResult.Row r : filtered) {
            Object key = groupCol == null ? "__ALL__"
                    : (r.fields() == null ? null : r.fields().get(groupCol));
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(r);
        }
        List<StructQueryResult.Row> outRows = new ArrayList<>();
        for (var e : groups.entrySet()) {
            BigDecimal aggValue = agg.field() == null
                    ? BigDecimal.valueOf(e.getValue().size()) // COUNT(*) 面=组行数
                    : computeAgg(agg.func(), aggCol, e.getValue());
            if (agg.havingOp() != null) {
                BigDecimal hv = toBigDecimal(agg.havingValue());
                if (aggValue == null || hv == null
                        || !havingKeep(aggValue, agg.havingOp(), hv)) {
                    continue; // HAVING 不过=组滤除（SQL 同构）
                }
            }
            Map<String, Object> fields = new LinkedHashMap<>();
            if (groupCol != null) {
                fields.put(groupCol, e.getKey());
            }
            fields.put("agg_value", aggValue);
            fields.put("agg_count", e.getValue().size());
            outRows.add(new StructQueryResult.Row(null, fields));
        }
        if (groupCol != null) {
            boolean desc = spec.sortDesc() == null || spec.sortDesc();
            outRows.sort((a, b) -> {
                BigDecimal av = toBigDecimal(a.fields().get("agg_value"));
                BigDecimal bv = toBigDecimal(b.fields().get("agg_value"));
                if (av == null && bv == null) {
                    return 0;
                }
                if (av == null) {
                    return 1; // null 尾置（排序族同构）
                }
                if (bv == null) {
                    return -1;
                }
                return desc ? bv.compareTo(av) : av.compareTo(bv);
            });
        }
        int limit = spec.topN() != null ? spec.topN()
                : Math.min(10, catalog != null ? catalog.maxTopN() : 10);
        return outRows.size() > limit ? new ArrayList<>(outRows.subList(0, limit)) : outRows;
    }

    /** 聚合计算（COUNT=非空计数；SUM/AVG/MIN/MAX=非空值累计；全空非 COUNT=SQL NULL 同构 null；
     *  AVG=固定 4 位小数 HALF_UP——缺省尺度面〔this.scale-divisor.scale〕会把 4.15 舍成 4.2，
     *  判例：BigDecimal.divide 带舍入模式=首选尺度截断，聚合小数面须显式定标）。 */
    private BigDecimal computeAgg(StructQuerySpec.AggFunc func, String aggCol,
                                  List<StructQueryResult.Row> groupRows) {
        List<BigDecimal> vals = new ArrayList<>();
        if (aggCol != null) {
            for (StructQueryResult.Row r : groupRows) {
                Object v = r.fields() == null ? null : r.fields().get(aggCol);
                BigDecimal d = toBigDecimal(v);
                if (d != null) {
                    vals.add(d);
                }
            }
        }
        return switch (func) {
            case COUNT -> BigDecimal.valueOf(vals.size());
            case SUM -> vals.stream().reduce(BigDecimal::add).orElse(null);
            case AVG -> vals.isEmpty() ? null
                    : vals.stream().reduce(BigDecimal::add).orElseThrow()
                    .divide(BigDecimal.valueOf(vals.size()), 4, java.math.RoundingMode.HALF_UP);
            case MIN -> vals.stream().min(BigDecimal::compareTo).orElse(null);
            case MAX -> vals.stream().max(BigDecimal::compareTo).orElse(null);
        };
    }

    /** HAVING 判定（validator 五集 {GT,GTE,LT,LTE,EQ}；BigDecimal compareTo 同构）。 */
    private boolean havingKeep(BigDecimal aggValue, StructQuerySpec.Op op, BigDecimal threshold) {
        int c = aggValue.compareTo(threshold);
        return switch (op) {
            case GT -> c > 0;
            case GTE -> c >= 0;
            case LT -> c < 0;
            case LTE -> c <= 0;
            case EQ -> c == 0;
            default -> throw new IllegalStateException("having op not executable: " + op);
        };
    }

    /** CX-C1：无别名尾段（t.前缀剥离后取规范尾列名；不再猜测规范化后缀）。 */
    private static String tailColumn(String column) {
        if (column == null) {
            return null;
        }
        int dot = column.lastIndexOf('.');
        return dot >= 0 ? column.substring(dot + 1) : column;
    }

    /** CX-C1：COVERS 覆盖判定委托 TimeRanges 单源（声明参数取 catalog post-filter，缺省=内置；含合并后非空守卫）。 */
    /** CX-C1: COVERS delegates to TimeRanges single source (declared format via caller-resolved postFilter). */
    private boolean coversKeep(Object v, Object window, SchemaCatalog.FieldSpec.PostFilterSpec pf) {
        int[] req = TimeRanges.parseWindow(window == null ? null : window.toString());
        if (req == null) {
            return false; // unparsable = filtered (honest-degrade isomorphism)
        }
        return TimeRanges.covers(v == null ? null : v.toString(), req[0], req[1],
                pf == null ? null : pf.allDayValues(),
                pf == null ? null : pf.segmentSeparators(),
                pf == null ? null : pf.rangeSeparators());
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


    /** CV-C1（op3）：坐标列键（catalog.geo 声明面；无声明=距离面跳过=既有条件化语义）。 */
    private static String latCol(SchemaCatalog catalog) {
        SchemaCatalog.GeoSpec g = catalog.geo();
        return g == null ? "lat" : g.latColumn();
    }

    private static String lngCol(SchemaCatalog catalog) {
        SchemaCatalog.GeoSpec g = catalog.geo();
        return g == null ? "lng" : g.lngColumn();
    }

    private static boolean hasGeoCols(StructQueryResult.Row r, SchemaCatalog catalog) {
        if (r.fields() == null) {
            return false;
        }
        SchemaCatalog.GeoSpec g = catalog.geo();
        return g == null
                ? r.fields().containsKey("lat") && r.fields().containsKey("lng")
                : r.fields().containsKey(g.latColumn()) && r.fields().containsKey(g.lngColumn());
    }
}