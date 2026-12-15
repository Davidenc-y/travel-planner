package com.agentic.framework.structquery.validate;

import com.agentic.framework.structquery.model.StructQuerySpec;
import com.agentic.framework.structquery.schema.SchemaCatalog;

import java.util.Collection;
import java.util.List;
import java.util.Set;

/**
 * CN-D5b：默认规格校验器（8 类拒绝路径；E-171 禁全表扫=零谓词强制）。
 *
 * <p>拒绝路径：①null spec ②空谓词（E-171）③列白名单外 ④算子白名单外
 * ⑤数值范围越界（FieldSpec.range="min,max"）⑥topN 超 maxTopN 帽
 * ⑦sqlOnly 字段但 SQL face 不可用（allowSqlOnly 由 QueryExecutor 按 compiler
 * 能力传入——sqlOnly 合法面走 D9 SQL 编译器）⑧sortBy 非白名单 sortKeys。
 * CV-C2（op3）新增：ref_lat/ref_lng_out_of_range（±90/±180）、topn_not_positive、
 * sort_conflict（sortBy 与 sortByDistance 互斥）。predicates==null 视为空表（不再 NPE）。
 * CV-C4a（op2/op3）新增：IN/NIN 值须 Collection 非空 ≤100 且逐项过 range；
 * orGroups 每组非空且逐谓词同白名单规则；or_distance_unsupported（OR 组与 distance
 * 互斥）；聚合——func/field 须在 FieldSpec.aggOps、groupBy 须在 fields、havingOp ∈
 * {GT,GTE,LT,LTE,EQ} 且须有 groupBy（having 值成对双向校验=C4a 补全披露：SQL 面
 * HAVING 需绑定值）；聚合查询免 E-171 谓词强制（当且仅当有 groupBy）；非空 orGroups
 * 同计有效谓词（E-171 精神=约束面豁免，披露）。校验失败抛
 * {@link SpecRejectException}（消息含路径标识，D6 面 WARN 落日志）。</p>
 */
public class DefaultSpecValidator implements SpecValidator {

    /** 拒绝异常（reason 供 D6 审计/WARN）。 */
    public static class SpecRejectException extends RuntimeException {

        public final String reason;

        public SpecRejectException(String reason) {
            super(reason);
            this.reason = reason;
        }
    }

    /** CV-C4a（op3）：havingOp 合法集。 */
    private static final Set<StructQuerySpec.Op> HAVING_OPS = Set.of(
            StructQuerySpec.Op.GT, StructQuerySpec.Op.GTE,
            StructQuerySpec.Op.LT, StructQuerySpec.Op.LTE, StructQuerySpec.Op.EQ);

    private final SchemaCatalog catalog;

    private final boolean allowSqlOnly;

    public DefaultSpecValidator(SchemaCatalog catalog, boolean allowSqlOnly) {
        this.catalog = catalog;
        this.allowSqlOnly = allowSqlOnly;
    }

    @Override
    public void validate(StructQuerySpec spec) {
        if (spec == null) {
            throw new SpecRejectException("null_spec");
        }
        // CT-F3⑤：DistanceClause 校验（radius 帽 (0,500]；计为有效谓词=E-171 禁全表扫豁免面）
        StructQuerySpec.DistanceClause dist = spec.distance();
        if (dist != null) {
            if (dist.radiusKm() <= 0 || dist.radiusKm() > 500) {
                throw new SpecRejectException("distance_radius_out_of_range:" + dist.radiusKm() + " not in (0,500]");
            }
            // CV-C2（op3）：ref 点范围帽
            if (dist.refLat() < -90 || dist.refLat() > 90) {
                throw new SpecRejectException("ref_lat_out_of_range:" + dist.refLat() + " not in [-90,90]");
            }
            if (dist.refLng() < -180 || dist.refLng() > 180) {
                throw new SpecRejectException("ref_lng_out_of_range:" + dist.refLng() + " not in [-180,180]");
            }
        }
        // CV-C4a（op2）：OR 组与 distance 互斥（排序/过滤语义单源）
        List<List<StructQuerySpec.Predicate>> orGroups = spec.orGroups();
        if (orGroups != null && !orGroups.isEmpty() && dist != null) {
            throw new SpecRejectException("or_distance_unsupported");
        }
        // CV-C4a（op2）：OR 组结构面——空组=畸形 spec，先于 E-171 报告精确诊断
        if (orGroups != null) {
            for (List<StructQuerySpec.Predicate> group : orGroups) {
                if (group == null || group.isEmpty()) {
                    throw new SpecRejectException("or_group_empty");
                }
            }
        }
        List<StructQuerySpec.Predicate> predicates = spec.predicates() == null
                ? List.of() : spec.predicates();
        // CV-C2（op3）：topN 正数强制
        if (spec.topN() != null && spec.topN() <= 0) {
            throw new SpecRejectException("topn_not_positive:" + spec.topN());
        }
        // CV-C2（op3）：sortBy 与 sortByDistance 互斥（排序语义单源）
        if (spec.sortBy() != null && dist != null && dist.sortByDistance()) {
            throw new SpecRejectException("sort_conflict:sortBy 与 sortByDistance 互斥");
        }
        // ②E-171：禁全表扫——至少 1 谓词强制（DistanceClause 计为有效谓词；CV-C4a：非空
        // orGroups 同计有效谓词〔约束面豁免〕；聚合免强制当且仅当有 groupBy）
        boolean orPresent = orGroups != null
                && orGroups.stream().anyMatch(g -> g != null && !g.isEmpty());
        boolean aggExempt = spec.aggregate() != null && spec.aggregate().groupBy() != null;
        // CY-C2a：目录级开关放行全局聚合/纯排序（开关关=旧行为）
        boolean globalAgg = spec.aggregate() != null && spec.aggregate().groupBy() == null
                && catalog != null && catalog.allowGlobalAggregate();
        // 审计修复：纯排序放行必须真的带排序键——否则开关开着时空规格（无谓词/无聚合/无排序）
        // 也能过校验，E-171“禁全表扫”形同虚设
        boolean pureSort = spec.aggregate() == null && spec.sortBy() != null
                && catalog != null && catalog.allowGlobalSort();
        if (predicates.isEmpty() && dist == null && !orPresent && !aggExempt && !globalAgg && !pureSort) {
            throw new SpecRejectException("no_predicates");
        }
        for (StructQuerySpec.Predicate p : predicates) {
            checkPredicate(p);
        }
        // CV-C4a（op2）：OR 组——逐谓词同白名单规则（空组结构面已前置）
        if (orGroups != null) {
            for (List<StructQuerySpec.Predicate> group : orGroups) {
                for (StructQuerySpec.Predicate p : group) {
                    checkPredicate(p);
                }
            }
        }
        // CV-C4a（op3）：聚合子句校验
        validateAggregate(spec.aggregate());
        // ⑥topN 帽
        if (spec.topN() != null && catalog != null && spec.topN() > catalog.maxTopN()) {
            throw new SpecRejectException("topn_over_cap:" + spec.topN() + ">" + catalog.maxTopN());
        }
        // ⑧sortBy 非白名单 sortKeys
        if (spec.sortBy() != null && catalog != null
                && !catalog.sortKeys().contains(spec.sortBy())) {
            throw new SpecRejectException("sortkey_not_in_whitelist:" + spec.sortBy());
        }
    }

    /** ③④⑤⑦单谓词白名单规则（主列表与 OR 组同源复用；CV-C4a：IN/NIN 值形态校验）。 */
    private void checkPredicate(StructQuerySpec.Predicate p) {
        SchemaCatalog.FieldSpec fs = catalog == null ? null : catalog.field(p.field());
        // ③列白名单外
        if (fs == null) {
            throw new SpecRejectException("field_not_in_whitelist:" + p.field());
        }
        // ④算子白名单外
        if (fs.ops() == null || p.op() == null || !fs.ops().contains(p.op())) {
            throw new SpecRejectException("op_not_allowed:" + p.field() + ":" + p.op());
        }
        // CX 审计修正（L1-2 NL 评测实弹，2026-12-06）：值为 null 的谓词此前一路过闸，到执行期才抛
        // NullPointerException（/execute 直打面=EXEC_ERROR）。现行算子全部带值——空值按 spec 面拒绝。
        if (p.value() == null) {
            throw new SpecRejectException("value_required:" + p.field() + ":" + p.op());
        }
        // ⑤数值范围越界（range="min,max"；仅数值型字段且 spec 值为 Number 时比对）
        if (fs.range() != null && p.value() instanceof Number n) {
            double[] bounds = rangeBounds(p.field(), fs.range());
            if (n.doubleValue() < bounds[0] || n.doubleValue() > bounds[1]) {
                throw new SpecRejectException(
                        "value_out_of_range:" + p.field() + ":" + n + " not in " + fs.range());
            }
        }
        // CV-C4a（op2）：IN/NIN 值须 Collection 非空 ≤100 且逐项过 range
        if (p.op() == StructQuerySpec.Op.IN || p.op() == StructQuerySpec.Op.NIN) {
            if (!(p.value() instanceof Collection<?> coll)) {
                throw new SpecRejectException("in_value_not_collection:" + p.field() + ":" + p.op());
            }
            if (coll.isEmpty()) {
                throw new SpecRejectException("in_value_empty:" + p.field());
            }
            if (coll.size() > 100) {
                throw new SpecRejectException("in_value_too_many:" + p.field() + ":" + coll.size());
            }
            if (fs.range() != null) {
                double[] bounds = rangeBounds(p.field(), fs.range());
                for (Object item : coll) {
                    if (item instanceof Number n) {
                        if (n.doubleValue() < bounds[0] || n.doubleValue() > bounds[1]) {
                            throw new SpecRejectException(
                                    "value_out_of_range:" + p.field() + ":" + n + " not in " + fs.range());
                        }
                    }
                }
            }
        }
        // ⑦sqlOnly 字段但 SQL face 不可用（allowSqlOnly=false 时拒绝）
        if (fs.sqlOnly() && !allowSqlOnly) {
            throw new SpecRejectException("sql_only_field_without_sql_face:" + p.field());
        }
    }

    /**
     * range="min,max" 解析（单值与 IN/NIN 逐项两面同源）。CX-C2 审计修正：未经 yml 绑定面校验的目录
     * （直构 FieldSpec）畸形 range=拒绝，而非抛裸 NumberFormatException / 数组越界。
     */
    private static double[] rangeBounds(String field, String range) {
        String[] parts = range.split(",");
        try {
            if (parts.length != 2) {
                throw new NumberFormatException("range must be 'min,max': " + range);
            }
            return new double[] {Double.parseDouble(parts[0].trim()), Double.parseDouble(parts[1].trim())};
        } catch (NumberFormatException e) {
            throw new SpecRejectException("range_invalid:" + field + ":" + range);
        }
    }

    /** CV-C4a（op3）：聚合校验（func/field ∈ aggOps、groupBy ∈ fields、having 成对合法）。 */
    private void validateAggregate(StructQuerySpec.Aggregate agg) {
        if (agg == null) {
            return;
        }
        if (agg.func() == null) {
            throw new SpecRejectException("agg_func_required");
        }
        if (agg.field() == null) {
            // COUNT(*) 语义面：field=null 仅 COUNT 合法
            if (agg.func() != StructQuerySpec.AggFunc.COUNT) {
                throw new SpecRejectException("aggregate_field_required:" + agg.func());
            }
        } else {
            SchemaCatalog.FieldSpec afs = catalog == null ? null : catalog.field(agg.field());
            if (afs == null) {
                throw new SpecRejectException("field_not_in_whitelist:" + agg.field());
            }
            if (afs.aggOps() == null || !afs.aggOps().contains(agg.func())) {
                throw new SpecRejectException("agg_func_not_allowed:" + agg.field() + ":" + agg.func());
            }
        }
        if (agg.groupBy() != null && (catalog == null || catalog.field(agg.groupBy()) == null)) {
            throw new SpecRejectException("agg_groupby_not_in_fields:" + agg.groupBy());
        }
        if (agg.havingOp() != null) {
            if (agg.groupBy() == null) {
                throw new SpecRejectException("having_requires_groupby");
            }
            if (!HAVING_OPS.contains(agg.havingOp())) {
                throw new SpecRejectException("having_op_not_allowed:" + agg.havingOp());
            }
            if (agg.havingValue() == null) {
                throw new SpecRejectException("having_value_required");
            }
        } else if (agg.havingValue() != null) {
            throw new SpecRejectException("having_value_without_op");
        }
    }
}
