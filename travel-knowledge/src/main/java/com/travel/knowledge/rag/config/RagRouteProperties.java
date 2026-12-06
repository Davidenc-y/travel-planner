package com.travel.knowledge.rag.config;

import com.agentic.framework.rag.route.RagRouteDecider;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

import java.util.List;

/**
 * BV-6：business-owned auto-RAG heuristic vocabulary and mode.
 *
 * <p>Vocabulary stays in the knowledge module; the framework decider receives only
 * neutral strings/sets and has no business imports.</p>
 */
@Component
@Validated
@ConfigurationProperties(prefix = "travel.rag.route")
public class RagRouteProperties {

    @NotNull
    private RagRouteDecider.Mode mode = RagRouteDecider.Mode.HYBRID_ONLY;
    private boolean allowNaiveSimple;
    private List<String> structuredMarkers = List.of();

    /** CV-G2b：catalog enabled → structured-markers 同源生成（=CityCatalog.cities()） */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.travel.common.geo.CityCatalog cityCatalog;

    @jakarta.annotation.PostConstruct
    void mergeCatalogMarkers() {
        if (cityCatalog != null && cityCatalog.isEnabled()) {
            structuredMarkers = java.util.List.copyOf(cityCatalog.cities());
        }
    }
    private List<String> naiveFriendlyKeywords = List.of();
    private List<String> selfRagTriggers = List.of();
    private List<String> correctiveTriggers = List.of();

    /** CK-C4：auto-router 热更面（键 travel.rag.route.auto-router-mode〔CV-G1 注释修正〕；缺省 "supervisor"=原 @Value 缺省语义）。 */
    private String autoRouterMode = "supervisor";

    /** CX-B3：supervisor 墙钟预算（键 travel.rag.route.supervisor-timeout-seconds；默认 8=原 TIMEOUT_SECONDS 常量现值）。 */
    private int supervisorTimeoutSeconds = 8;

    public int getSupervisorTimeoutSeconds() {
        return supervisorTimeoutSeconds;
    }

    public void setSupervisorTimeoutSeconds(int supervisorTimeoutSeconds) {
        this.supervisorTimeoutSeconds = supervisorTimeoutSeconds;
    }

    public String getAutoRouterMode() {
        return autoRouterMode;
    }

    public void setAutoRouterMode(String autoRouterMode) {
        this.autoRouterMode = autoRouterMode == null ? "supervisor" : autoRouterMode;
    }

    public RagRouteDecider.Mode getMode() {
        return mode;
    }

    public void setMode(RagRouteDecider.Mode mode) {
        this.mode = mode == null ? RagRouteDecider.Mode.HYBRID_ONLY : mode;
    }

    public boolean isAllowNaiveSimple() {
        return allowNaiveSimple;
    }

    public void setAllowNaiveSimple(boolean allowNaiveSimple) {
        this.allowNaiveSimple = allowNaiveSimple;
    }

    public List<String> getStructuredMarkers() {
        return structuredMarkers;
    }

    public void setStructuredMarkers(List<String> structuredMarkers) {
        this.structuredMarkers = nullSafe(structuredMarkers);
    }

    public List<String> getNaiveFriendlyKeywords() {
        return naiveFriendlyKeywords;
    }

    public void setNaiveFriendlyKeywords(List<String> naiveFriendlyKeywords) {
        this.naiveFriendlyKeywords = nullSafe(naiveFriendlyKeywords);
    }

    public List<String> getSelfRagTriggers() {
        return selfRagTriggers;
    }

    public void setSelfRagTriggers(List<String> selfRagTriggers) {
        this.selfRagTriggers = nullSafe(selfRagTriggers);
    }

    public List<String> getCorrectiveTriggers() {
        return correctiveTriggers;
    }

    public void setCorrectiveTriggers(List<String> correctiveTriggers) {
        this.correctiveTriggers = nullSafe(correctiveTriggers);
    }

    private static List<String> nullSafe(List<String> values) {
        return values == null ? List.of() : List.copyOf(values);
    }
}
