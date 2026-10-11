package com.travel.common.entity.itinerary;

import com.travel.common.entity.base.BaseEntity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;

/**
 * 行程实体（t_itinerary）
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_itinerary")
public class Itinerary extends BaseEntity {

    /** 用户 ID */
    private Long userId;

    /** 目的地 */
    private String destination;

    /** 天数 */
    private Integer days;

    /** 预算 */
    private BigDecimal budget;

    /** JSON: 兴趣数组 */
    private String interests;

    /** 出行人员: 独行/情侣/家庭/朋友 */
    private String party;

    /** 开始日期 yyyy-MM-dd */
    private String startDate;

    /** 状态: DRAFT/GENERATED/CONFIRMED/ARCHIVED */
    private String status;

    /** 行程标题 */
    private String title;

    /** JSON: 行程详情 */
    private String content;

    /** JSON: 思维导图 */
    private String mindmapData;

    /** 估算总费用 */
    private BigDecimal estimatedCost;

    /** 幂等键 UUID */
    private String clientRequestId;

    /** M13-2a：发起会话 ID（chat 规划/REFINE 回写关联；页面生成为空时 null） */
    private String sessionId;

    /** M11-1：版本号（每次终态内容变化递增，默认 1） */
    private Integer version;

    /** M11-1：上次→本次 diff JSON（保留/调整/新增/删除四列表） */
    private String versionDiff;
}
