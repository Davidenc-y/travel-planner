package com.travel.knowledge.rag.support;

import lombok.extern.slf4j.Slf4j;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * CL-E3 盒 B：检索端约束参数面（/api/v1/rag/search 可选 query 参数 → ConstraintFilterEngine
 * post-retrieval 链）。休眠面（观测期）：总闸 travel.precise-constraint.enabled=false 期间
 * chat 侧不发约束参数=零行为；参数面先行为 chat→knowledge 跨进程传播（E2 parser 产出→
 * HTTP query 参数）提供落点（E-158：开闸=审计段纪律）。
 *
 * <p>分支 (a) 披露：ES range/sort + Milvus expr 参数化=真检索索引面改造（mapping 数值型
 * 预检+双面同构），涉及 reindex 窗=本批不动数据面（方案 v1.2 索引面事实条款）；本类
 * 承载 (b)(c) 分支全量面+sortByTicketPrice 排序面，(a) 分支挂 W-1 联动候选。</p>
 */
@Slf4j
public class ConstraintRequestParams {

    private final BigDecimal ticketPriceMax;
    private final BigDecimal ratingMin;
    private final String openHoursAfter;
    private final String openHoursBefore;
    private final Integer topN;
    private final String sortBy;

    private ConstraintRequestParams(BigDecimal ticketPriceMax, BigDecimal ratingMin,
                                    String openHoursAfter, String openHoursBefore,
                                    Integer topN, String sortBy) {
        this.ticketPriceMax = ticketPriceMax;
        this.ratingMin = ratingMin;
        this.openHoursAfter = openHoursAfter;
        this.openHoursBefore = openHoursBefore;
        this.topN = topN;
        this.sortBy = sortBy;
    }

    /** 全 null 判定（休眠面：无任何约束参数=零行为）。 */
    public boolean absent() {
        return ticketPriceMax == null && ratingMin == null
                && openHoursAfter == null && openHoursBefore == null
                && topN == null && sortBy == null;
    }

    /** 参数解析（knowledge 端独立面：字符串 query 参数宽松校验，非法值静默降级 null=零行为）。 */
    public static ConstraintRequestParams of(String ticketPriceMax, String ratingMin,
                                             String openHoursAfter, String openHoursBefore,
                                             String topN, String sortBy) {
        try {
            BigDecimal tpm = isBlank(ticketPriceMax) ? null : new BigDecimal(ticketPriceMax.trim());
            BigDecimal rm = isBlank(ratingMin) ? null : new BigDecimal(ratingMin.trim());
            Integer tn = isBlank(topN) ? null : Integer.valueOf(topN.trim());
            String oha = validTime(openHoursAfter);
            String ohb = validTime(openHoursBefore);
            String sb = isBlank(sortBy) ? null
                    : ("rating".equals(sortBy.trim()) || "ticket_price".equals(sortBy.trim())
                    ? sortBy.trim() : null);
            return new ConstraintRequestParams(tpm, rm, oha, ohb, tn, sb);
        } catch (Exception e) {
            log.info("[ConstraintParams] 参数解析失败（休眠面零行为）: {}", e.getMessage());
            return new ConstraintRequestParams(null, null, null, null, null, null);
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static String validTime(String t) {
        if (isBlank(t)) {
            return null;
        }
        String v = t.trim();
        LocalTime.parse(v, DateTimeFormatter.ofPattern("HH:mm")); // 非法抛出→外层降级
        return v;
    }

    /** post-retrieval 链应用（ratingMin→openHours→budgetMax 截断（ticketPriceMax 面即截断）/排序）。
     *  candidates 元素须可经 adapter 取 metric/openHours/docId（知识检索卡面）。 */
    public <T> List<T> apply(List<T> candidates,
                             java.util.function.Function<T, BigDecimal> ticketPriceOf,
                             java.util.function.Function<T, BigDecimal> ratingOf,
                             java.util.function.Function<T, Integer> freeEntryOf,
                             java.util.function.Function<T, String> openHoursOf) {
        if (absent() || candidates == null || candidates.isEmpty()) {
            return candidates;
        }
        List<T> out = candidates;
        if (ratingMin != null) {
            out = ConstraintFilterEngine.filterByRating(out,
                    (T c) -> (com.travel.knowledge.entity.AttractionMetric) wrapRatingMetric(ratingOf.apply(c)),
                    ratingMin);
        }
        if (openHoursAfter != null || openHoursBefore != null) {
            LocalTime after = openHoursAfter == null ? null
                    : LocalTime.parse(openHoursAfter, DateTimeFormatter.ofPattern("HH:mm"));
            LocalTime before = openHoursBefore == null ? null
                    : LocalTime.parse(openHoursBefore, DateTimeFormatter.ofPattern("HH:mm"));
            out = ConstraintFilterEngine.filterByOpenHours(out,
                    (T c) -> wrapText(openHoursOf.apply(c)), after, before);
        }
        if (ticketPriceMax != null) {
            out = ConstraintFilterEngine.enforceBudget(out,
                    (T c) -> (com.travel.knowledge.entity.AttractionMetric) wrapPrice(ticketPriceOf.apply(c)),
                    ticketPriceMax);
        }
        if ("ticket_price".equals(sortBy)) {
            out = ConstraintFilterEngine.sortByTicketPrice(out,
                    (T c) -> (com.travel.knowledge.entity.AttractionMetric) wrapPrice(ticketPriceOf.apply(c)));
        }
        if (topN != null && out.size() > topN) {
            out = out.subList(0, topN);
        }
        return out;
    }

    private static com.travel.knowledge.entity.AttractionMetric wrapPrice(BigDecimal v) {
        return AttractionMetricLike.of(v, null, null);
    }

    private static com.travel.knowledge.entity.AttractionMetric wrapRatingMetric(BigDecimal v) {
        return AttractionMetricLike.of(null, v, null);
    }

    private static String wrapText(String text) {
        return text;
    }

    /** 引擎适配轻量载体（避免 knowledge 主面直接依赖 entity——CL-D3 解耦律同构）。 */
    private static final class AttractionMetricLike
            extends com.travel.knowledge.entity.AttractionMetric {
        private AttractionMetricLike(BigDecimal price, BigDecimal rating, String openHours) {
            if (price != null) {
                setTicketPrice(price);
            }
            if (rating != null) {
                setRating(rating);
            }
            setOpenHours(openHours);
        }

        private static AttractionMetricLike of(BigDecimal price, BigDecimal rating, String openHours) {
            return new AttractionMetricLike(price, rating, openHours);
        }
    }
}
