package com.travel.knowledge.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.travel.knowledge.entity.AttractionMetric;
import org.apache.ibatis.annotations.Mapper;

/**
 * 景点指标 MyBatis Mapper（BU-3b：t_attraction_metric 1:1 表）。
 * BaseMapper 起步（方案 §四 BU-3b①：无 XML）——批量读经 selectByIds 族，
 * 写路径（writeback/import merge）经 updateById/insertById 直更。
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Mapper
public interface AttractionMetricMapper extends BaseMapper<AttractionMetric> {
}
