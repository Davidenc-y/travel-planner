package com.travel.knowledge.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.travel.knowledge.entity.AttractionMetric;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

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

    /**
     * BV-3：指标初值/重索引标记的原子 upsert。
     *
     * <p>新行插入 {@code indexed=0/free_entry=0}；已有行仅重置 {@code indexed=0}，
     * 保留既有指标值。单条 SQL 消除 select-then-insert/update 的并发窗口。</p>
     */
    @Insert("""
            INSERT INTO t_attraction_metric (attraction_id, indexed, free_entry)
            VALUES (#{attractionId}, 0, 0)
            ON DUPLICATE KEY UPDATE indexed = 0
            """)
    int upsertInitialMetric(@Param("attractionId") Long attractionId);
}
