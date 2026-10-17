package com.travel.knowledge.service;

import com.travel.knowledge.entity.AttractionMetric;
import com.travel.knowledge.view.AttractionView;
import com.travel.knowledge.repository.AttractionMetricMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 指标拼装器（BU-3b②：读拼装/写分解双向原语，业务层零框架侵入）。
 *
 * <p>R16 读路径重定义：检索路径不读 MySQL（SearchResult 由 ES/Milvus payload
 * 组装不受影响）；MySQL 读 JOIN 面=景点浏览 AttractionService.list（实体直出
 * JSON 不合并则删列后价格/开放时间丢失=功能回归）+ETL 索引读。本器提供：</p>
 * <ul>
 *   <li>{@link #loadMetricMap}：按 id 批量读指标表（浏览两查合并的批读面，
 *       2.7k 行分批 500）；</li>
 *   <li>{@link #splitFrom}：Attraction → 指标记录（写路径分解原语，3b-ii
 *       writeback/import 双表事务用）；</li>
 *   <li>{@link #mergeInto}：指标记录 → 回填 Attraction 视图（读拼装原语，
 *       删列后浏览 JSON 契约键保持——分表契约冻结㊿⁺ 的浏览功能面）。</li>
 * </ul>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MetricAssembler {

    /** 批读分批上限（2.7k 行 / 500 ≈ 6 批，IN 子句安全界） */
    static final int BATCH_SIZE = 500;

    private final AttractionMetricMapper metricMapper;

    /** 按 id 批量读指标表 → attractionId → metric 映射（空入参/空结果安全=空映射）。 */
    public Map<Long, AttractionMetric> loadMetricMap(Collection<Long> attractionIds) {
        if (attractionIds == null || attractionIds.isEmpty()) {
            return Collections.emptyMap();
        }
        List<Long> ids = List.copyOf(attractionIds);
        Map<Long, AttractionMetric> out = new HashMap<>(ids.size() * 2);
        for (int from = 0; from < ids.size(); from += BATCH_SIZE) {
            List<Long> batch = ids.subList(from, Math.min(from + BATCH_SIZE, ids.size()));
            List<AttractionMetric> rows = metricMapper.selectBatchIds(batch);
            if (rows != null) {
                for (AttractionMetric m : rows) {
                    out.put(m.getAttractionId(), m);
                }
            }
        }
        return out;
    }

    /** 单指标读取（null 安全）。 */
    public AttractionMetric loadMetric(Long attractionId) {
        if (attractionId == null) {
            return null;
        }
        return metricMapper.selectById(attractionId);
    }

    /** 指标缺失时的全 NULL 视图（浏览路径 1:1 语义=无指标行按全 NULL 呈现）。 */
    public static AttractionMetric emptyMetric(Long attractionId) {
        AttractionMetric m = new AttractionMetric();
        m.setAttractionId(attractionId);
        return m;
    }

    /**
     * 读拼装原语：指标记录 11 字段回填 Attraction（视图语义——删列后浏览 JSON
     * 契约键保持；metric 为 null 视作全 NULL 填充=不覆盖 target 现值时传 empty）。
     */
    public void mergeInto(AttractionView target, AttractionMetric metric) {
        if (target == null) {
            return;
        }
        AttractionMetric m = metric == null ? emptyMetric(null) : metric;
        target.setRating(m.getRating());
        target.setRatingCount(m.getRatingCount());
        target.setTicketPrice(m.getTicketPrice());
        target.setFreeEntry(m.getFreeEntry());
        target.setOpenHours(m.getOpenHours());
        target.setOpenHoursNorm(m.getOpenHoursNorm());
        target.setRecommendedDuration(m.getRecommendedDuration());
        target.setRecommendedDurationMin(m.getRecommendedDurationMin());
        target.setEnrichSource(m.getEnrichSource());
        target.setEnrichUpdatedAt(m.getEnrichUpdatedAt());
        target.setIndexed(m.getIndexed());
    }

    /**
     * 写分解原语：Attraction 11 指标字段 → 独立指标记录（attractionId 显式传——
     * 分表后写入以主表 id 关联；split 本身不做任何 DB 操作）。
     */
    public AttractionMetric splitFrom(AttractionView source, Long attractionId) {
        AttractionMetric m = new AttractionMetric();
        m.setAttractionId(attractionId != null ? attractionId
                : (source == null ? null : source.getId()));
        if (source == null) {
            return m;
        }
        m.setRating(source.getRating());
        m.setRatingCount(source.getRatingCount());
        m.setTicketPrice(source.getTicketPrice());
        m.setFreeEntry(source.getFreeEntry());
        m.setOpenHours(source.getOpenHours());
        m.setOpenHoursNorm(source.getOpenHoursNorm());
        m.setRecommendedDuration(source.getRecommendedDuration());
        m.setRecommendedDurationMin(source.getRecommendedDurationMin());
        m.setEnrichSource(source.getEnrichSource());
        m.setEnrichUpdatedAt(source.getEnrichUpdatedAt());
        m.setIndexed(source.getIndexed());
        return m;
    }
}
