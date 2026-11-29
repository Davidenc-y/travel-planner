package com.travel.knowledge.view;

import com.travel.common.entity.attraction.Attraction;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.ToString;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 景点浏览视图（BU-3b-ii：t_attraction LEFT JOIN t_attraction_metric 读模型）。
 *
 * <p>分表契约冻结㊿⁺ 的浏览功能面：删列后价格/开放时间/评分等 11 指标值经 JOIN
 * 仍在浏览 JSON 中（键集与分表前实体直出形态一致=前端零改动）；排序面
 * ORDER BY m.rating 随 JOIN 落 SQL（分页语义正确性要求排序在库侧）。</p>
 *
 * <p>形态注记：继承 Attraction 保证 PageResult&lt;Attraction&gt;/控制器签名与既有
 * 测试零跟改；11 指标字段为视图自有副本——BU-3b-iv（R10 定版）实体侧副本已消除
 * （父类 11 指标/富化列已分表 t_attraction_metric），本视图为唯一承载面。
 * JOIN SQL 列别名=本类属性名（camelCase），MyBatis 自动映射。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Data
@ToString(callSuper = true)
@EqualsAndHashCode(callSuper = true)
public class AttractionView extends Attraction {

    /** 评分 0-5（指标表） */
    private BigDecimal rating;

    /** 评分人数（指标表） */
    private Integer ratingCount;

    /** 门票价格（指标表） */
    private BigDecimal ticketPrice;

    /** 是否免费（指标表） */
    private Integer freeEntry;

    /** 开放时间（指标表） */
    private String openHours;

    /** DG-1b 规范化营业时间（指标表） */
    private String openHoursNorm;

    /** 推荐时长（指标表） */
    private String recommendedDuration;

    /** DG-1b 规范化时长分钟（指标表） */
    private Integer recommendedDurationMin;

    /** 补充来源（指标表） */
    private String enrichSource;

    /** 补充来源更新时间（指标表） */
    private LocalDateTime enrichUpdatedAt;

    /** 是否已索引（指标表） */
    private Integer indexed;
}
