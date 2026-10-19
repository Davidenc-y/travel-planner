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
    private List<String> naiveFriendlyKeywords = List.of();
    private List<String> selfRagTriggers = List.of();
    private List<String> correctiveTriggers = List.of();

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
