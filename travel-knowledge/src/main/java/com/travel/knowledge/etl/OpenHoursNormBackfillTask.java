package com.travel.knowledge.etl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.travel.knowledge.entity.AttractionMetric;
import com.travel.knowledge.repository.AttractionMetricMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * CY-C1b：开放时间规范化历史数据补算——按批扫描 open_hours 非空且 open_hours_norm 空的行，
 * 逐行重算（normalizeOpenHoursRecognized，不可识别=null 不强写），返回更新行数。
 * 触发面=EtlController 的内部令牌端点（任务中心记账），执行器不调度。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OpenHoursNormBackfillTask {

    private final AttractionMetricMapper metricMapper;

    /** 分批补算：batchSize≤0 归一为默认 2000；返回本调用实际 UPDATE 的行数（无可补行=0）。 */
    public int backfill(int batchSize) {
        int size = Math.max(1, batchSize <= 0 ? 2000 : batchSize);
        List<AttractionMetric> rows = metricMapper.selectList(new LambdaQueryWrapper<AttractionMetric>()
                .isNotNull(AttractionMetric::getOpenHours)
                .ne(AttractionMetric::getOpenHours, "")
                .and(w -> w.isNull(AttractionMetric::getOpenHoursNorm)
                        .or().eq(AttractionMetric::getOpenHoursNorm, ""))
                .orderByAsc(AttractionMetric::getAttractionId)
                .last("LIMIT " + size));
        int updated = 0;
        for (AttractionMetric row : rows) {
            String normalized = AttractionFieldNormalizer.normalizeOpenHoursRecognized(row.getOpenHours());
            if (normalized == null) {
                continue; // 不可识别=null 不强写（保持 NULL 待人工）
            }
            AttractionMetric patch = new AttractionMetric();
            patch.setAttractionId(row.getAttractionId());
            patch.setOpenHoursNorm(normalized);
            if (metricMapper.updateById(patch) > 0) {
                updated++;
            }
        }
        log.info("[OpenHoursNormBackfill] 补算完成: scanned={}, updated={}", rows.size(), updated);
        return updated;
    }
}
