package com.travel.domain.config;

import jakarta.validation.constraints.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

/**
 * BV-5：Agent → model role bindings. Defaults preserve the pre-BV-5 wiring.
 */
@Component
@Validated
@ConfigurationProperties(prefix = "travel.chat.agent-models")
public class AgentModelBindingsProperties {

    private static final String ROLE_PATTERN = "main|mid|light";

    @Pattern(regexp = ROLE_PATTERN)
    private String supervisor = "main";

    @Pattern(regexp = ROLE_PATTERN)
    private String preferenceAnalysis = "light";

    @Pattern(regexp = ROLE_PATTERN)
    private String attractionFilter = "main";

    @Pattern(regexp = ROLE_PATTERN)
    private String routeArrangement = "main";

    @Pattern(regexp = ROLE_PATTERN)
    private String budgetEstimation = "light";

    /** Stable business binding lookup; unknown names deliberately use the main role. */
    public String roleFor(String agentName) {
        if (agentName == null) {
            return "main";
        }
        return switch (agentName) {
            case "supervisor" -> supervisor;
            case "preference_analysis" -> preferenceAnalysis;
            case "attraction_filter" -> attractionFilter;
            case "route_arrangement" -> routeArrangement;
            case "budget_estimation" -> budgetEstimation;
            default -> "main";
        };
    }

    public String getSupervisor() {
        return supervisor;
    }

    public void setSupervisor(String supervisor) {
        this.supervisor = supervisor;
    }

    public String getPreferenceAnalysis() {
        return preferenceAnalysis;
    }

    public void setPreferenceAnalysis(String preferenceAnalysis) {
        this.preferenceAnalysis = preferenceAnalysis;
    }

    public String getAttractionFilter() {
        return attractionFilter;
    }

    public void setAttractionFilter(String attractionFilter) {
        this.attractionFilter = attractionFilter;
    }

    public String getRouteArrangement() {
        return routeArrangement;
    }

    public void setRouteArrangement(String routeArrangement) {
        this.routeArrangement = routeArrangement;
    }

    public String getBudgetEstimation() {
        return budgetEstimation;
    }

    public void setBudgetEstimation(String budgetEstimation) {
        this.budgetEstimation = budgetEstimation;
    }
}
