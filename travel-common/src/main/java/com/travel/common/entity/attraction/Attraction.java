package com.travel.common.entity.attraction;

import com.travel.common.entity.base.BaseEntity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.TableField;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 景点实体（t_attraction）
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_attraction")
public class Attraction extends BaseEntity {

    /** 景点名称 */
    private String name;

    /** 城市 */
    private String city;

    /** 区县 */
    private String district;

    /** 类型: CULTURE/NATURE/FOOD/SHOPPING/FAMILY/LEISURE */
    private String type;

    /** 详细描述 */
    private String description;

    /** 纬度 */
    private Double lat;

    /** 经度 */
    private Double lng;

    /** 详细地址 */
    private String address;

    /** 开放时间 */
    private String openHours;

    /** 门票价格 */
    private BigDecimal ticketPrice;

    /** 是否免费: 0=否, 1=是 */
    private Integer freeEntry;

    /** 评分 0-5 */
    private BigDecimal rating;

    /** 评分人数 */
    private Integer ratingCount;

    /** JSON 数组: ["文化","历史"] */
    private String tags;

    /** 推荐时长: 3-4小时 */
    private String recommendedDuration;

    /** 图片 OSS URL */
    private String imageUrl;

    /** 数据源 POI ID（F110-B 幂等键：高德 poi id 等） */
    @TableField("poi_id")
    private String poiId;

    /** 来源: ctrip/mafengwo/manual */
    private String source;

    /** 是否已索引到 Milvus/ES */
    private Integer indexed;

    /** M8-5：补充来源标记（web_enrich/wikidata；与主 source 语义分离） */
    @TableField("enrich_source")
    private String enrichSource;

    /** M8-5：补充来源更新时间（7 天防抖依据） */
    @TableField("enrich_updated_at")
    private LocalDateTime enrichUpdatedAt;

    /** DG-1b：规范化营业时间（normalizeOpenHours 输出；列 open_hours_norm，DDL 由人工/审计执行） */
    private String openHoursNorm;

    /** DG-1b：规范化推荐游玩时长分钟数（normalizeDuration 输出；列 recommended_duration_min） */
    private Integer recommendedDurationMin;
}
