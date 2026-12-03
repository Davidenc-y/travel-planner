package com.travel.knowledge.rag.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * CW-H1 V3：RAG 联网补全与回写业务配置（自 AgenticRagProperties.WebSearch 迁入业务侧，
 * 保持 Nacos/yml 键路径 {@code travel.rag.web-search.*} 不变=零运行变化）。
 */
@Component
@ConfigurationProperties(prefix = "travel.rag.web-search")
public class WebSearchEnrichProperties {

    private List<String> enrichFields = new ArrayList<>();
    private boolean writebackEnabled = false;
    private String fillMode = "sync";

    public List<String> getEnrichFields() {
        return enrichFields;
    }

    public void setEnrichFields(List<String> enrichFields) {
        this.enrichFields = enrichFields == null ? new ArrayList<>() : enrichFields;
    }

    public boolean isWritebackEnabled() {
        return writebackEnabled;
    }

    public void setWritebackEnabled(boolean writebackEnabled) {
        this.writebackEnabled = writebackEnabled;
    }

    public String getFillMode() {
        return fillMode;
    }

    public void setFillMode(String fillMode) {
        this.fillMode = fillMode == null ? "sync" : fillMode;
    }

    public boolean isAsyncFillMode() {
        return "async".equalsIgnoreCase(fillMode);
    }
}
