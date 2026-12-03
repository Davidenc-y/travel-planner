package com.agentic.framework.structquery.exec;

import com.agentic.framework.structquery.model.StructQueryResult;
import com.agentic.framework.structquery.model.StructQuerySpec;

import java.util.List;

/** CV-C5（op1）：审计全路径记录（status/entity/specSummary/sql/bindings/costMs/before/
 *  after/unknown/rejectReason/userId/requestId 十二面）。specSummary=`字段:OP:值类型`
 *  结构摘要（禁谓词值原文=防 PII 落审计，op5 同源单点）。entity/userId/requestId=
 *  调用方上下文面（框架执行器单实体面 null 透传，业务适配提供宿主主实体名）。 */
public record QueryAuditRecord(String status, String entity, String specSummary, String sql,
                               List<Object> bindings, long costMs, int beforeCount, int afterCount,
                               int unknownCount, String rejectReason, String userId, String requestId) {

    /** spec 结构摘要（`字段:OP:值类型|…`+orGroups/agg/distance 计数面；禁值原文）。 */
    public static String summarize(StructQuerySpec spec) {
        if (spec == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder();
        List<StructQuerySpec.Predicate> ps = spec.predicates() == null ? List.of() : spec.predicates();
        for (StructQuerySpec.Predicate p : ps) {
            sb.append(p.field()).append(':').append(p.op()).append(':')
                    .append(p.value() == null ? "null" : p.value().getClass().getSimpleName())
                    .append('|');
        }
        List<List<StructQuerySpec.Predicate>> og = spec.orGroups();
        if (og != null && !og.isEmpty()) {
            sb.append("orGroups=").append(og.size()).append('|');
        }
        if (spec.aggregate() != null) {
            sb.append("agg=").append(spec.aggregate().func())
                    .append(':').append(spec.aggregate().field())
                    .append(":groupBy=").append(spec.aggregate().groupBy());
            if (spec.aggregate().havingOp() != null) {
                sb.append(":having=").append(spec.aggregate().havingOp());
            }
            sb.append('|');
        }
        if (spec.distance() != null) {
            sb.append("distance=radius").append(spec.distance().radiusKm()).append('|');
        }
        sb.append("topN=").append(spec.topN()).append("|sortBy=").append(spec.sortBy());
        return sb.toString();
    }
}
