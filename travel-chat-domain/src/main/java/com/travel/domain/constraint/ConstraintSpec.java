package com.travel.domain.constraint;

import java.math.BigDecimal;

/** CL-E2：封闭 schema 约束规格（fail-closed：解析失败/超时/缺字段→empty()回落常规路径）。 */
public record ConstraintSpec(BigDecimal budgetMax, BigDecimal ticketPriceMax, BigDecimal ratingMin,
                             String openHoursAfter, String openHoursBefore, Integer topN, String sortBy) {
    public static ConstraintSpec empty() {
        return new ConstraintSpec(null, null, null, null, null, null, null);
    }

    public boolean present() {
        return budgetMax != null || ticketPriceMax != null || ratingMin != null
                || openHoursAfter != null || openHoursBefore != null || topN != null || sortBy != null;
    }
}
