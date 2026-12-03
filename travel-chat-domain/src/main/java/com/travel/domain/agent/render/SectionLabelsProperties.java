package com.travel.domain.agent.render;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * CW-K3：节标签配置属性（{@code travel.chat.response.section-labels}），
 * 由 Spring Environment / Nacos 统一绑定，替代原绕过 Environment 的静态直读。
 */
@Component
@ConfigurationProperties(prefix = "travel.chat.response")
public class SectionLabelsProperties {

    private Map<String, String> sectionLabels = new LinkedHashMap<>();

    public Map<String, String> getSectionLabels() {
        return sectionLabels;
    }

    public void setSectionLabels(Map<String, String> sectionLabels) {
        this.sectionLabels = sectionLabels == null ? new LinkedHashMap<>() : new LinkedHashMap<>(sectionLabels);
    }
}
