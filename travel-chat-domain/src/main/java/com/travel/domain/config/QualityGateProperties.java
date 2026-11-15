package com.travel.domain.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * CN-B4b：写回质量门三开关（yml travel.chat.itinerary-writeback.quality-gate.* 单源）。
 *
 * <p>committed 默认 = 2 / 0.5 / true（缺陷修复态，02 复审定版：P1-03 用户裁决硬阻断+
 * 目标优先原则）；回退值 = 0 / 1.0 / false（旧行为一键回退）。非迁移场景的原生定值
 * （E-169 不适用）；灰度 carrier=Nacos 同键。</p>
 *
 * <p>CO-C1（2026-11-14）：committed yml 载体已同步上移至本前缀（原嵌 supervisor 节下=
 * 错位死载体，绑定恒落类内默认——值等价零行为差纯载体修正）；Nacos 真载体前缀归审计段
 * 核对（快照零命中离线不可定谳）。</p>
 */
@Data
@Component
@ConfigurationProperties(prefix = "travel.chat.itinerary-writeback.quality-gate")
public class QualityGateProperties {

    /** 有效景点数下限（默认 2；0=旧行为：仅结构门） */
    private int minValidAttractions = 2;

    /** 占位景点占比上限（默认 0.5；1.0=旧行为：占比面永不拒） */
    private double maxPlaceholderRatio = 0.5;

    /** ERROR 冲突硬阻断（B4c 消费；默认 true=修复态） */
    private boolean errorConflictBlock = true;
}
