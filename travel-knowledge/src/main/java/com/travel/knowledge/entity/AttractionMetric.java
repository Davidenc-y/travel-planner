package com.travel.knowledge.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 景点指标/富化实体（t_attraction_metric，BU-3a 分表产物 1:1 表）。
 *
 * <p>BU-3b（R10 定版 11 列）：rating/rating_count/ticket_price/free_entry/
 * open_hours/open_hours_norm/recommended_duration/recommended_duration_min/
 * enrich_source/enrich_updated_at/indexed——与 t_attraction 原始数据分离；
 * 主键=attraction_id（1:1，FK→t_attraction.id ON DELETE CASCADE），故不继承
 * BaseEntity（其 @TableId AUTO id 列在本表不存在）。{@code source}（爬取来源）
 * 属原始数据留主表，与本实体 enrich_source 语义分离（R10 反混淆）。</p>
 *
 * <p>部署序列（R26）：执行器段零 DDL——建表/回填/删列三脚本归审计段按序执行；
 * 本实体代码按"列已分表"假设直写，与主表残留列正交=中间态安全（残留列仅死重）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Data
@TableName("t_attraction_metric")
public class AttractionMetric implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 景点 ID（=t_attraction.id，1:1 主键） */
    @TableId(value = "attraction_id", type = IdType.INPUT)
    private Long attractionId;

    /** 评分 0-5 */
    private BigDecimal rating;

    /** 评分人数 */
    private Integer ratingCount;

    /** 门票价格 */
    private BigDecimal ticketPrice;

    /** 是否免费: 0=否, 1=是 */
    private Integer freeEntry;

    /** 开放时间 */
    private String openHours;

    /** DG-1b：规范化营业时间（列 open_hours_norm） */
    private String openHoursNorm;

    /** 推荐时长: 3-4小时 */
    private String recommendedDuration;

    /** DG-1b：规范化推荐游玩时长分钟数（列 recommended_duration_min） */
    private Integer recommendedDurationMin;

    /** M8-5：补充来源标记（web_enrich/wikidata；与主表 source 语义分离） */
    @TableField("enrich_source")
    private String enrichSource;

    /** M8-5：补充来源更新时间（7 天防抖依据） */
    @TableField("enrich_updated_at")
    private LocalDateTime enrichUpdatedAt;

    /** 是否已索引到 Milvus/ES */
    private Integer indexed;

    /** 创建时间 */
    @TableField(value = "created_at", fill = com.baomidou.mybatisplus.annotation.FieldFill.INSERT)
    private LocalDateTime createdAt;

    /** 更新时间 */
    @TableField(value = "updated_at", fill = com.baomidou.mybatisplus.annotation.FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
