package com.travel.knowledge.rag.support;

import com.travel.common.util.OpenHoursParser;
import com.travel.knowledge.entity.AttractionMetric;
import lombok.extern.slf4j.Slf4j;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * CL-E3 盒 A：post-retrieval 约束过滤引擎（三分支 (b)(c) 纯 Java 面——ratingMin 批读
 * metric 过滤/openHours 文本时段覆盖/budgetMax Σticket_price 聚合截断）。(a) 分支
 * （ES range/sort + Milvus expr 参数化）=盒 B 与 HybridRagStrategy 接线同批。
 *
 * <p>方案披露天花板：ratingMin 过滤仅作用于检索前 K 内候选（metric 批读面），非全库
 * 精确；rating 入索引=W-1 重嵌窗联动候选（enrich-fields 增 rating），本批不动数据面。
 * ratingMin 空信号（metric 全 0）→全部候选被过滤=空集诚实降级（方案断言面）。</p>
 */
@Slf4j
/*
 * CT-F1③：收敛裁定=保留引擎本体（受挫登记）——框架 InMemoryCompiler 三面语义分歧实证：
 * ①ticketPriceMax null/0 保留+计数（CM-F1 诚实放行）vs 框架 LTE null 过滤（SQL 诚实面）；
 * ②ratingMin 0=无信号过滤 vs 框架 GTE 数值面；③openHours=OpenHoursParser 丰富解析 vs
 * 框架 COVERS 朴素 HH:mm-HH:mm 切分。行为等价前提证伪（CT-F1④ 独立期望值凭证=
 * InMemoryCompilerYmlSemanticsTest，yml schema 语义锚）→ F2 shadow 双跑量化后由审计段
 * 裁决（禁本批硬改任一面）。本类=生产消费方 ConstraintRequestParams.apply 唯一权威面保留。 */
public class ConstraintFilterEngine {

    private ConstraintFilterEngine() {
    }

    /** ratingMin 过滤（metric 批读入参由调用方提供=零新 SQL；rating==null/0=无信号候选→过滤）。 */
    public static <T> List<T> filterByRating(List<T> candidates,
            java.util.function.Function<T, AttractionMetric> metricOf, BigDecimal ratingMin) {
        if (ratingMin == null || candidates == null || candidates.isEmpty()) {
            return candidates;
        }
        List<T> out = new ArrayList<>();
        for (T c : candidates) {
            AttractionMetric metric = metricOf.apply(c);
            BigDecimal rating = metric == null ? null : metric.getRating();
            if (rating != null && rating.compareTo(ratingMin) >= 0) {
                out.add(c);
            }
        }
        log.info("[ConstraintFilter] ratingMin={}: {} -> {} 候选（空集=诚实降级）",
                ratingMin, candidates.size(), out.size());
        return out;
    }

    /** CM-F1：ticketPriceMax 逐个比较（原 enforceBudget Σ聚合截断退役=budgetMax 移出检索面，
     *  javadoc 注明：整趟预算约束属规划面非检索面）——每候选 ticketPrice ≤ max 保留；
     *  价格未知/0/null 保留（诚实放行）并计数披露（日志面；响应 DTO 计数=F3 面）。 */
    public static <T> List<T> filterByTicketPriceMax(List<T> candidates,
            java.util.function.Function<T, BigDecimal> priceOf, BigDecimal max) {
        return filterByTicketPriceMax(candidates, priceOf, max, null);
    }

    /** CM-F3：计数曝光重载（unknownOut[0]=unknown-kept 计数；null=静默）。 */
    public static <T> List<T> filterByTicketPriceMax(List<T> candidates,
            java.util.function.Function<T, BigDecimal> priceOf, BigDecimal max, int[] unknownOut) {
        if (max == null || candidates == null || candidates.isEmpty()) {
            return candidates;
        }
        List<T> out = new ArrayList<>();
        int unknown = 0;
        int dropped = 0;
        for (T c : candidates) {
            BigDecimal price = priceOf.apply(c);
            if (price == null || price.signum() <= 0) {
                unknown++;
                out.add(c);
                continue;
            }

            if (price.compareTo(max) <= 0) {
                out.add(c);
            } else {
                dropped++;
            }
        }
        if (unknownOut != null && unknownOut.length > 0) {
            unknownOut[0] = unknown;
        }
        log.info("[ConstraintFilter] ticketPriceMax={}: kept={} dropped={} unknown-kept={}",
                max, out.size(), dropped, unknown);
        return out;
    }

    /** CM-F1：sortBy=rating 降序（与 ticket_price 同型；未知 rating 末位保序）。 */
    public static <T> List<T> sortByRatingDesc(List<T> candidates,
            java.util.function.Function<T, BigDecimal> ratingOf) {
        if (candidates == null || candidates.isEmpty()) {
            return candidates;
        }
        List<T> out = new ArrayList<>(candidates);
        out.sort((a, b) -> {
            BigDecimal ra = ratingOf.apply(a);
            BigDecimal rb = ratingOf.apply(b);
            if (ra == null && rb == null) return 0;
            if (ra == null) return 1;
            if (rb == null) return -1;
            return rb.compareTo(ra);
        });
        return out;
    }

    /** CM-F1：freeOnly 过滤（free_entry==1 保留；复用 RagFilterBuilder free_entry=1 语义）。
     *  未知 freeEntry=丢弃（free-only 语境下未知=不满足硬约束，诚实面）。 */
    public static <T> List<T> filterByFreeOnly(List<T> candidates,
            java.util.function.Function<T, Integer> freeEntryOf) {
        if (candidates == null || candidates.isEmpty()) {
            return candidates;
        }
        List<T> out = new ArrayList<>();
        for (T c : candidates) {
            Integer fe = freeEntryOf.apply(c);
            if (fe != null && fe == 1) {
                out.add(c);
            }
        }
        log.info("[ConstraintFilter] freeOnly: {} -> {} 候选", candidates.size(), out.size());
        return out;
    }

    private static BigDecimal priceOf(AttractionMetric metric) {
        if (metric == null) {
            return BigDecimal.ZERO;
        }
        if (metric.getFreeEntry() != null && metric.getFreeEntry() == 1) {
            return BigDecimal.ZERO;
        }
        return metric.getTicketPrice() == null ? BigDecimal.ZERO : metric.getTicketPrice();
    }

    /** openHours 时段覆盖过滤：openHoursAfter（不早于）+ openHoursBefore（不晚于）双条件——
     *  openHours 文本经 OpenHoursParser 解析（null/不可解析=过滤掉=诚实面：无法证实时段则不保）。 */
    public static <T> List<T> filterByOpenHours(List<T> candidates,
            java.util.function.Function<T, String> openHoursOf,
            LocalTime after, LocalTime before) {
        if (after == null && before == null) {
            return candidates;
        }
        List<T> out = new ArrayList<>();
        for (T c : candidates) {
            String text = openHoursOf.apply(c);
            var hours = OpenHoursParser.parse(text);
            if (hours.isEmpty()) {
                continue; // 不可解析=无法证实覆盖=不保留（诚实降级）
            }
            LocalTime open = hours.get().open();
            LocalTime close = hours.get().close();
            // 覆盖语义：用户访问窗 [after, before] 须落在开放时段内
            // （open ≤ after && close ≥ before——CL-E3 (c)：开放时间覆盖判定）
            boolean ok = (after == null || !open.isAfter(after))
                    && (before == null || !close.isBefore(before));
            if (ok) {
                out.add(c);
            }
        }
        log.info("[ConstraintFilter] openHours after={} before={}: -> {} 候选",
                after, before, out.size());
        return out;
    }

    /** 按排序键升序排序（sortBy=ticket_price 面；sortBy=rating 走 ES sort 盒 B，此处不实现）。 */
    public static <T> List<T> sortByTicketPrice(List<T> candidates,
            java.util.function.Function<T, AttractionMetric> metricOf) {
        List<T> out = new ArrayList<>(candidates);
        Map<T, BigDecimal> cache = new LinkedHashMap<>();
        for (T c : out) {
            cache.put(c, priceOf(metricOf.apply(c)));
        }
        out.sort((a, b) -> cache.get(a).compareTo(cache.get(b)));
        return out;
    }
}
