package com.travel.knowledge.rag.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** CX-C1：openHours 覆盖引擎开关（键 travel.rag.constraint.open-hours-engine；§十五 矩阵在册）。
 *  unified（默认）=TimeRanges 单源新语义；legacy=原 OpenHoursParser 路径（一键回退）。 */
@Component
@ConfigurationProperties(prefix = "travel.rag.constraint")
public class OpenHoursEngineProperties {

    private String openHoursEngine = "unified";

    public String getOpenHoursEngine() {
        return openHoursEngine;
    }

    public void setOpenHoursEngine(String openHoursEngine) {
        this.openHoursEngine = openHoursEngine == null ? "unified" : openHoursEngine;
    }

    public boolean isLegacy() {
        return "legacy".equalsIgnoreCase(openHoursEngine);
    }
}
