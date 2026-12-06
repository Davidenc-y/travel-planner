package com.travel.knowledge.structquery;

import com.agentic.framework.structquery.model.StructQueryResult;
import com.travel.common.entity.attraction.Attraction;
import com.travel.knowledge.entity.AttractionMetric;
import com.travel.knowledge.repository.AttractionMapper;
import com.travel.knowledge.repository.AttractionMetricMapper;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * CW-C5b + CW 审计修复：attraction 实体的 {@link EntityResultAssembler} 生产实现——
 * 按 SQL 返回 ID 顺序双表批量回补（t_attraction + t_attraction_metric），保持行序单源。
 */
@Component
public class AttractionResultAssembler implements EntityResultAssembler {

    private final AttractionMapper attractionMapper;
    private final AttractionMetricMapper metricMapper;

    public AttractionResultAssembler(AttractionMapper attractionMapper, AttractionMetricMapper metricMapper) {
        this.attractionMapper = attractionMapper;
        this.metricMapper = metricMapper;
    }

    @Override
    public boolean supports(String entity) {
        return "attraction".equalsIgnoreCase(entity);
    }

    @Override
    public List<StructQueryNlFacade.StructQueryRow> assemble(List<StructQueryResult.Row> sqlRows) {
        if (sqlRows == null || sqlRows.isEmpty()) {
            return List.of();
        }
        List<Long> ids = sqlRows.stream()
                .map(r -> parseLong(r.id()))
                .filter(Objects::nonNull)
                .toList();
        Map<Long, Attraction> attractions = ids.isEmpty() ? Map.of()
                : nullSafe(attractionMapper.selectBatchIds(ids)).stream()
                .collect(Collectors.toMap(Attraction::getId, a -> a, (a, b) -> a));
        Map<Long, AttractionMetric> metrics = ids.isEmpty() ? Map.of()
                : nullSafe(metricMapper.selectBatchIds(ids)).stream()
                .collect(Collectors.toMap(AttractionMetric::getAttractionId, m -> m, (a, b) -> a));
        List<StructQueryNlFacade.StructQueryRow> rows = new ArrayList<>(sqlRows.size());
        for (StructQueryResult.Row r : sqlRows) {
            Long id = parseLong(r.id());
            Attraction a = id == null ? null : attractions.get(id);
            AttractionMetric m = id == null ? null : metrics.get(id);
            Map<String, Object> f = r.fields() == null ? Map.of() : r.fields();
            rows.add(new StructQueryNlFacade.StructQueryRow(
                    r.id(),
                    a != null ? a.getName() : null,
                    a != null ? a.getCity() : null,
                    a != null ? a.getType() : null,
                    m != null && m.getRating() != null ? m.getRating().doubleValue() : null,
                    m != null && m.getTicketPrice() != null ? m.getTicketPrice().doubleValue() : null,
                    m != null && m.getFreeEntry() != null ? m.getFreeEntry() == 1 : null,
                    m != null ? m.getOpenHours() : null,
                    a != null ? a.getLat() : null,
                    a != null ? a.getLng() : null,
                    f.get("distance_km") instanceof Number n ? n.doubleValue() : null,
                    a != null ? a.getDistrict() : null,
                    m != null ? m.getRecommendedDuration() : null,   // 审计修正：字段在 AttractionMetric 上（原误记为不存在）
                    truncateDescription(a != null ? a.getDescription() : null)));   // CX-C6：截 200 字
        }
        return rows;
    }

    private static <T> List<T> nullSafe(List<T> list) {
        return list == null ? List.of() : list;
    }

    private static Long parseLong(String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        try {
            return Long.valueOf(id.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** CX-C6: description truncate to 200 chars. */
    private static String truncateDescription(String desc) {
        if (desc == null) return null;
        return desc.length() > 200 ? desc.substring(0, 200) : desc;
    }
}