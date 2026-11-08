package com.travel.domain.constraint;

import java.math.BigDecimal;

/** CL-E2：封闭 schema 约束规格（fail-closed：解析失败/超时/缺字段→empty()回落常规路径）。
 *  CM-F1：budgetMax 移除（整趟预算约束属规划面非检索面，Spec/模板/引擎三面删）+freeOnly 加入。 */
public record ConstraintSpec(BigDecimal ticketPriceMax, BigDecimal ratingMin, Boolean freeOnly,
                             String openHoursAfter, String openHoursBefore, Integer topN, String sortBy) {
    public static ConstraintSpec empty() {
        return new ConstraintSpec(null, null, null, null, null, null, null);
    }

    public boolean present() {
        return ticketPriceMax != null || ratingMin != null || freeOnly != null
                || openHoursAfter != null || openHoursBefore != null || topN != null || sortBy != null;
    }
}
