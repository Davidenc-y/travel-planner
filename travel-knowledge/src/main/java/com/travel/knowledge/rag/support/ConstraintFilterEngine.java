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

    /** budgetMax 聚合截断：按原序累加 ticketPrice（freeEntry=true 计 0；null 计 0=不贡献超支），
     *  超 budgetMax 的候选开始截断（保序保留首 k 个未超支者）。 */
    public static <T> List<T> enforceBudget(List<T> candidates,
            java.util.function.Function<T, AttractionMetric> metricOf, BigDecimal budgetMax) {
        if (budgetMax == null || candidates == null || candidates.isEmpty()) {
            return candidates;
        }
        List<T> out = new ArrayList<>();
        BigDecimal spent = BigDecimal.ZERO;
        for (T c : candidates) {
            AttractionMetric metric = metricOf.apply(c);
            BigDecimal price = priceOf(metric);
            if (spent.add(price).compareTo(budgetMax) <= 0) {
                out.add(c);
                spent = spent.add(price);
            } else {
                log.info("[ConstraintFilter] budgetMax={} 截断（累计 {} 超），丢弃后续候选",
                        budgetMax, spent);
                break;
            }
        }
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
