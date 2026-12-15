package com.travel.common.entity.attraction;

import com.travel.common.entity.base.BaseEntity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.TableField;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 景点实体（t_attraction，原始数据表）。
 *
 * <p>BU-3b-iv（R10 定版）：11 指标/富化列已分表 t_attraction_metric——本实体只承载
 * 原始数据；指标读面经 AttractionView（JOIN 视图），写面经指标表 Mapper。
 * {@code source}（爬取来源）属原始数据留本表（R10 反混淆）。</p>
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

    /** JSON 数组: ["文化","历史"] */
    private String tags;

    /** 图片 URL（MinIO 等对象存储） */
    private String imageUrl;

    /** 数据源 POI ID（F110-B 幂等键：高德 poi id 等） */
    @TableField("poi_id")
    private String poiId;

    /** 来源: amap/manual（实际来源=amap 爬虫或人工录入） */
    private String source;

}
