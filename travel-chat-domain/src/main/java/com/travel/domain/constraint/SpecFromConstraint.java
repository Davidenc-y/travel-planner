package com.travel.domain.constraint;

import com.agentic.framework.structquery.model.StructQuerySpec;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * CW-C5a：ConstraintSpec（Map 形态）→ StructQuerySpec 确定性映射（纯函数，零 LLM）。
 * 逐字段映射：城市 → city EQ、类型 → type EQ、价格上限 → ticket_price LTE、
 * 免费 → free_entry EQ 1、评分下限 → rating GTE、距离 → DistanceClause{refName,radiusKm}；
 * 关键词（name LIKE）当前 Op 族无 LIKE → 放弃该谓词并整体返回 empty（NL 路径接管）。
 */
public final class SpecFromConstraint {

    private SpecFromConstraint() {
    }

    /** 映射入口；任一字段无法表达 → empty（确定性面只在"完全可表达"时启用）。 */
    public static Optional<StructQuerySpec> of(Map<String, Object> constraintSpec) {
        if (constraintSpec == null || constraintSpec.isEmpty()) {
            return Optional.empty();
        }
        // 关键词（LIKE 语义）=当前 Op 族不可表达 → 整体放弃
        if (constraintSpec.containsKey("keyword") && constraintSpec.get("keyword") != null
                && !String.valueOf(constraintSpec.get("keyword")).isBlank()) {
            return Optional.empty();
        }
        List<StructQuerySpec.Predicate> predicates = new ArrayList<>();
        StructQuerySpec.DistanceClause distance = null;

        Object city = constraintSpec.get("city");
        if (city != null && !String.valueOf(city).isBlank()) {
            predicates.add(new StructQuerySpec.Predicate("city", StructQuerySpec.Op.EQ,
                    stripCitySuffix(String.valueOf(city))));
        }
        Object type = constraintSpec.get("type");
        if (type != null && !String.valueOf(type).isBlank()) {
            predicates.add(new StructQuerySpec.Predicate("type", StructQuerySpec.Op.EQ,
                    String.valueOf(type).toUpperCase()));
        }
        Object priceMax = constraintSpec.get("ticketPriceMax");
        if (priceMax instanceof BigDecimal bd) {
            predicates.add(new StructQuerySpec.Predicate("ticket_price", StructQuerySpec.Op.LTE, bd));
        } else if (priceMax instanceof Number num) {
            predicates.add(new StructQuerySpec.Predicate("ticket_price", StructQuerySpec.Op.LTE,
                    BigDecimal.valueOf(num.doubleValue())));
        }
        Object freeOnly = constraintSpec.get("freeOnly");
        if (Boolean.TRUE.equals(freeOnly)) {
            predicates.add(new StructQuerySpec.Predicate("free_entry", StructQuerySpec.Op.EQ, 1));
        }
        Object ratingMin = constraintSpec.get("ratingMin");
        if (ratingMin instanceof BigDecimal bd) {
            predicates.add(new StructQuerySpec.Predicate("rating", StructQuerySpec.Op.GTE, bd));
        } else if (ratingMin instanceof Number num) {
            predicates.add(new StructQuerySpec.Predicate("rating", StructQuerySpec.Op.GTE,
                    BigDecimal.valueOf(num.doubleValue())));
        }
        Object refName = constraintSpec.get("refName");
        Object radiusKm = constraintSpec.get("radiusKm");
        if (refName != null && !String.valueOf(refName).isBlank() && radiusKm instanceof Number num) {
            double radius = num.doubleValue();
            if (radius <= 0 || radius > 500) {
                return Optional.empty(); // 超出 DefaultSpecValidator 帽=不可表达
            }
            distance = new StructQuerySpec.DistanceClause(0, 0, radius, false); // refLat/refLng 由 NL 侧解析（确定性面不挂未解析坐标）
            return Optional.empty(); // 参考点坐标未解析=不可完整表达 → NL 接管
        }
        if (predicates.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new StructQuerySpec(List.copyOf(predicates), null, null, distance));
    }

    private static String stripCitySuffix(String city) {
        String c = city.trim();
        if (c.endsWith("市") && c.length() > 2) {
            c = c.substring(0, c.length() - 1);
        }
        return c;
    }
}
