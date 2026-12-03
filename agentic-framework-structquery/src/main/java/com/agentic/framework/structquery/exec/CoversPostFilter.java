package com.agentic.framework.structquery.exec;

import com.agentic.framework.structquery.model.StructQuerySpec;
import com.agentic.framework.structquery.plan.LogicalPlan;
import com.agentic.framework.structquery.schema.SchemaCatalog;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * CW-C3：时间段覆盖后过滤算子（type == time_range 且 op == COVERS）。
 * 支持多时段（; 分隔）、跨午夜（如 20:00-02:00）、空窗=false、不可解析=false；零业务名词。
 */
public final class CoversPostFilter implements PostFilter {

    @Override
    public boolean supports(SchemaCatalog.FieldSpec field, StructQuerySpec.Op op) {
        return field != null && "time_range".equalsIgnoreCase(field.type())
                && op == StructQuerySpec.Op.COVERS;
    }

    @Override
    public List<Map<String, Object>> apply(List<Map<String, Object>> rows, LogicalPlan.Predicate predicate) {
        if (rows == null || rows.isEmpty() || predicate == null || predicate.value() == null) {
            return List.of();
        }
        int[] req = parseWindow(String.valueOf(predicate.value()));
        if (req == null) {
            return List.of();
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            if (row == null) {
                continue;
            }
            Object raw = row.get(predicate.field());
            // CW 审计修复：SQL 阶段若以规范化物理列名（<field>_norm）投影且未另起逻辑别名，兼容按 _norm 后缀取列
            if (raw == null) {
                raw = row.get(predicate.field() + "_norm");
            }
            if (raw != null && covers(String.valueOf(raw), req[0], req[1])) {
                out.add(row);
            }
        }
        return List.copyOf(out);
    }

    /** 判定多时段串（"HH:mm-HH:mm;..." 或 "全天"）是否覆盖请求窗口 [reqStart, reqEnd]。 */
    public static boolean covers(String rangeText, int reqStart, int reqEnd) {
        if (rangeText == null || rangeText.isBlank()) {
            return false;
        }
        String t = rangeText.trim();
        if ("全天".equals(t) || "00:00-24:00".equals(t)) {
            return true;
        }
        String[] segments = t.split("[;；,，]");
        for (String seg : segments) {
            int[] win = parseSegment(seg.trim());
            if (win == null) {
                continue;
            }
            int s = win[0];
            int e = win[1];
            if (e >= s) {
                if (reqEnd >= reqStart && s <= reqStart && e >= reqEnd) {
                    return true;
                }
            } else {
                // 跨午夜时段 [s, 1440) U [0, e]
                if (reqEnd >= reqStart) {
                    if (reqStart >= s || reqEnd <= e) {
                        return true;
                    }
                } else {
                    if (reqStart >= s && reqEnd <= e) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** 解析请求窗口（支持 "HH:mm,HH:mm" 或 "HH:mm-HH:mm"）。 */
    static int[] parseWindow(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String s = raw.trim();
        String[] parts = s.contains(",") ? s.split(",", 2) : s.split("-", 2);
        if (parts.length != 2) {
            return null;
        }
        int a = parseMinutes(parts[0].trim());
        int b = parseMinutes(parts[1].trim());
        if (a < 0 || b < 0) {
            return null;
        }
        return new int[]{a, b};
    }

    private static int[] parseSegment(String seg) {
        String[] parts = seg.split("[-~—–]", 2);
        if (parts.length != 2) {
            return null;
        }
        int a = parseMinutes(parts[0].trim());
        int b = parseMinutes(parts[1].trim());
        if (a < 0 || b < 0) {
            return null;
        }
        return new int[]{a, b};
    }

    private static int parseMinutes(String hhmm) {
        int colon = hhmm.indexOf(':');
        if (colon <= 0 || colon == hhmm.length() - 1) {
            return -1;
        }
        try {
            int h = Integer.parseInt(hhmm.substring(0, colon));
            int m = Integer.parseInt(hhmm.substring(colon + 1));
            if (h == 24 && m == 0) {
                return 1440;
            }
            if (h < 0 || h > 23 || m < 0 || m > 59) {
                return -1;
            }
            return h * 60 + m;
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
