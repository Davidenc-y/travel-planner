package com.travel.domain.memory;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * RK-1：景点候选注入策略。low-confidence-policy=filter（默认）丢弃 RerankGate
 * 标记的低置信候选并在全滤时注入拒答指引；keep 回退为旧全量注入行为。
 *
 * <p>注册方式对照同包 RagInjectionProperties 既有先例（@Component + @ConfigurationProperties，
 * A-1 自审裁决 R4：03 骨架未含注册机制，按本仓实际装配先例适配，否则构造注入缺 bean）。</p>
 */
@Component
@ConfigurationProperties(prefix = "travel.rag.attraction-candidates")
public class RagInjectionPolicy {

    /** filter（默认）| hard-filter（AF-1a）| keep */
    private String lowConfidencePolicy = "filter";

    /** CE-C1：全滤兜底保留条数（all-filtered-keep-top，默认 0=现行为逐字节等价；>0 时取被滤项 score 最高 N 条构建 lowConfidence 标注卡片注入） */
    private int allFilteredKeepTop = 0;

    /** CE-C1：兜底 score-floor（all-filtered-floor，默认 0.02≈gate 0.0305 的 2/3；被滤项最高分<floor 仍拒答=离域免疫，AR-4 R4-2） */
    private double allFilteredFloor = 0.02;

    public boolean isFilterEnabled() {
        return "filter".equalsIgnoreCase(lowConfidencePolicy);
    }

    /** AF-1a：hard-filter=只丢弃 hardLowConfidence 候选（soft 保留注入）；filter=现状丢全部 lowConfidence；keep=全注入 */
    public boolean isHardFilterEnabled() {
        return "hard-filter".equalsIgnoreCase(lowConfidencePolicy);
    }

    public void setLowConfidencePolicy(String v) { this.lowConfidencePolicy = v; }

    public int getAllFilteredKeepTop() { return allFilteredKeepTop; }
    public void setAllFilteredKeepTop(int v) { this.allFilteredKeepTop = v; }

    public double getAllFilteredFloor() { return allFilteredFloor; }
    public void setAllFilteredFloor(double v) { this.allFilteredFloor = v; }
}
