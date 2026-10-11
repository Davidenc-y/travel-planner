package com.travel.common.entity.profile;

import com.travel.common.entity.base.BaseEntity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 用户旅游画像实体（t_travel_profile）
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_travel_profile")
public class TravelProfile extends BaseEntity {

    /** 用户 ID */
    private Long userId;

    /** JSON: 常去目的地 ["北京","上海"] */
    private String preferredDestinations;

    /** JSON: 偏好兴趣 ["文化","美食"] */
    private String preferredInterests;

    /** 预算区间: 3000-5000 */
    private String budgetRange;

    /** 出行风格: ECONOMY/COMFORT/LUXURY */
    private String travelStyle;

    /** M11-4：消费水平 ECONOMICAL/STANDARD/COMFORT（默认 STANDARD；用于预算餐费个性化） */
    private String consumeLevel;

    /** JSON: 历史行程摘要 */
    private String historyTrips;

    /** M17-1：LLM 压缩摘要独立通道（与 historyTrips 的 JSON 数组形态分离；过渡期双写） */
    private String historySummary;

    /** M17-1：最后写入来源观测（update/record-trip/compact） */
    private String updatedSource;

    /** 累计行程数 */
    private Integer totalTrips;

    /** M3-8：乐观锁版本号（并发更新防 lost-update） */
    @Version
    private Integer version;
}
