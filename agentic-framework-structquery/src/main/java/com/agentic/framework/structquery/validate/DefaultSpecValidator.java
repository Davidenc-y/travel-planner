package com.agentic.framework.structquery.validate;

import com.agentic.framework.structquery.model.StructQuerySpec;
import com.agentic.framework.structquery.schema.SchemaCatalog;

import java.util.List;

/**
 * CN-D5b：默认规格校验器（8 类拒绝路径；E-171 禁全表扫=零谓词强制）。
 *
 * <p>拒绝路径：①null spec ②空谓词（E-171）③列白名单外 ④算子白名单外
 * ⑤数值范围越界（FieldSpec.range="min,max"）⑥topN 超 maxTopN 帽
 * ⑦sqlOnly 字段但 SQL face 不可用（allowSqlOnly 由 QueryExecutor 按 compiler
 * 能力传入——sqlOnly 合法面走 D9 SQL 编译器）⑧sortBy 非白名单 sortKeys。
 * 校验失败抛 {@link SpecRejectException}（消息含路径标识，D6 面 WARN 落日志）。</p>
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
        }
        List<StructQuerySpec.Predicate> predicates = spec.predicates();
        // ②E-171：禁全表扫——至少 1 谓词强制（DistanceClause 计为有效谓词）
        if ((predicates == null || predicates.isEmpty()) && dist == null) {
            throw new SpecRejectException("no_predicates");
        }
        for (StructQuerySpec.Predicate p : predicates) {
            SchemaCatalog.FieldSpec fs = catalog == null ? null : catalog.field(p.field());
            // ③列白名单外
            if (fs == null) {
                throw new SpecRejectException("field_not_in_whitelist:" + p.field());
            }
            // ④算子白名单外
            if (fs.ops() == null || p.op() == null || !fs.ops().contains(p.op())) {
                throw new SpecRejectException("op_not_allowed:" + p.field() + ":" + p.op());
            }
            // ⑤数值范围越界（range="min,max"；仅数值型字段且 spec 值为 Number 时比对）
            if (fs.range() != null && p.value() instanceof Number n) {
                String[] parts = fs.range().split(",");
                double min = Double.parseDouble(parts[0].trim());
                double max = Double.parseDouble(parts[1].trim());
                if (n.doubleValue() < min || n.doubleValue() > max) {
                    throw new SpecRejectException(
                            "value_out_of_range:" + p.field() + ":" + n + " not in " + fs.range());
                }
            }
            // ⑦sqlOnly 字段但 SQL face 不可用（allowSqlOnly=false 时拒绝）
            if (fs.sqlOnly() && !allowSqlOnly) {
                throw new SpecRejectException("sql_only_field_without_sql_face:" + p.field());
            }
        }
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
}
