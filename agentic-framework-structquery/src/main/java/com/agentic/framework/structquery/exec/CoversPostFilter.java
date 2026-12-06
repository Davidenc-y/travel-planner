package com.agentic.framework.structquery.exec;

import com.agentic.framework.structquery.model.StructQuerySpec;
import com.agentic.framework.structquery.plan.LogicalPlan;
import com.agentic.framework.structquery.schema.SchemaCatalog;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * CW-C3 → CX-C1：时间段覆盖后过滤算子（type == time_range 且 op == COVERS）。
 * 支持多时段、跨午夜、空窗=false、不可解析=false；全时段标记/规范化列名/分隔符均经
 * schema post-filter 声明（见 SchemaCatalog.FieldSpec.PostFilterSpec），未声明=内置缺省；
 * 判定实现单源=TimeRanges（本类零业务字面量，中立化门禁面）。
 */
public final class CoversPostFilter implements PostFilter {

    @Override
    public boolean supports(SchemaCatalog.FieldSpec field, StructQuerySpec.Op op) {
        return field != null && "time_range".equalsIgnoreCase(field.type())
                && op == StructQuerySpec.Op.COVERS;
    }

    @Override
    public List<Map<String, Object>> apply(List<Map<String, Object>> rows, LogicalPlan.Predicate predicate,
                                           SchemaCatalog.FieldSpec field) {
        if (rows == null || rows.isEmpty() || predicate == null || predicate.value() == null) {
            return List.of();
        }
        int[] req = TimeRanges.parseWindow(String.valueOf(predicate.value()));
        if (req == null) {
            return List.of();
        }
        SchemaCatalog.FieldSpec.PostFilterSpec pf = field == null ? null : field.postFilter();
        String column = pf != null && pf.column() != null && !pf.column().isBlank()
                ? pf.column() : tailColumn(predicate.field());
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            if (row == null) {
                continue;
            }
            Object raw = row.get(column);
            if (raw != null && TimeRanges.covers(String.valueOf(raw), req[0], req[1],
                    pf == null ? null : pf.allDayValues(),
                    pf == null ? null : pf.segmentSeparators(),
                    pf == null ? null : pf.rangeSeparators())) {
                out.add(row);
            }
        }
        return List.copyOf(out);
    }

    /** 无别名尾段（t.前缀剥离后取规范尾列名；不再猜测规范化后缀）。 */
    static String tailColumn(String column) {
        if (column == null) {
            return null;
        }
        int dot = column.lastIndexOf('.');
        return dot >= 0 ? column.substring(dot + 1) : column;
    }
}
