package com.travel.knowledge.rag.quality;

import org.springframework.validation.annotation.Validated;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.DecimalMin;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * M8-9d：候选质量感知选择配置（对应 yml {@code travel.rag.quality.*}）。
 *
 * <p>默认关闭（enabled=false）→ 模板出口顺序截断，行为与现状逐字节一致；
 * 灰度开启后放大召回池并按「融合分 × (1 + α×质量分)」截断 topK。</p>
 */
@Data
@Component
@ConfigurationProperties(prefix = "travel.rag.quality")
@Validated
public class QualityProperties {

    /** 总开关（默认 false，回滚零风险） */
    private boolean enabled = false;

    /** 召回放大池：检索量放大到 max(topK, candidatePool)，由质量截断收回 topK */
    @Min(1) private int candidatePool = 20;

    /** 质量分加权系数 α：最终分 = 融合分 × (1 + α×质量分) */
    @DecimalMin("0.0") private double weight = 0.35;

    /** 描述非空加分 */
    @DecimalMin("0.0") private double descriptionWeight = 0.35;

    /** 评分 > 0 加分 */
    @DecimalMin("0.0") private double ratingWeight = 0.25;

    /** 图片 URL 非空加分 */
    @DecimalMin("0.0") private double imageWeight = 0.10;

    /** 标签非空加分 */
    @DecimalMin("0.0") private double tagsWeight = 0.10;

    /** 描述为空扣分 */
    private double emptyDescriptionPenalty = 0.20;

    /** 评分缺失或 ≤ 0 扣分 */
    private double zeroRatingPenalty = 0.10;

    /** M9-1：精确名称命中优先开关（默认 true，纯排序规则无数据风险；false=直通现状） */
    private boolean exactMatchBoost = true;

    /**
     * CU-1（遗留 #25）：查询包含完整景点名即置顶（不受长度差门限制）。
     * 缺省 false=行为与 M9-1 逐字节等价（可一键回退）。开启后形如
     * "小平岛广场在大连哪个区"（长度差 5）的精确事实问句才命中——M9-1 的
     * {@code abs(len(q)-len(name)) <= 2} 只覆盖"雍和宫（北京）"式窄后缀场景。
     * 最短名长门（{@link #exactMatchContainMinNameLen}）防短名（如"公园"）误命中。
     */
    private boolean exactMatchContainBoost = false;

    /** 包含式置顶的最短景点名长度（低于此值不触发包含式，防泛名误命中）。 */
    private int exactMatchContainMinNameLen = 3;

    /** CV-E4：精确匹配深度归一开关（括注剥离/标点剥离/主名分隔；默认 false=浅归一旧行为）。 */
    private boolean exactMatchNormalize = false;
}
