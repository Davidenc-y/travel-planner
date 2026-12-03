package com.travel.domain.constraint;

import com.agentic.framework.structquery.model.StructQuerySpec;

import java.util.Map;
import java.util.Optional;

/**
 * CW-C5a：结构化查询决策门——OFF/非约束意图 → LEGACY；spec 可确定性表达且无需 NL →
 * DIRECT_SPEC；否则 NL。ENFORCE 下按 kind 与策略：AGGREGATE(策略 aggregate) → FACTS；
 * LIST 且 complete&&ordered 且策略 listOrdered → REPLACE；LIST 且 complete 且策略
 * listCompleteFilter → FILTER_THEN_RANK；LIST 截断 → VERIFY（可选）；否则 FALLBACK（只计数）。
 */
public class StructQueryGate {

    /** 决策种类。 */
    public enum Decision {
        LEGACY, DIRECT_SPEC, NL, FACTS, REPLACE, FILTER_THEN_RANK, VERIFY, FALLBACK
    }

    public record GateDecision(Decision decision, StructQuerySpec spec, String reason) {
    }

    private final StructQueryIntentService intentService;

    private final EnforcePolicy policy;

    public StructQueryGate(StructQueryIntentService intentService, EnforcePolicy policy) {
        this.intentService = intentService;
        this.policy = policy;
    }

    /** 决策入口（mode 由调用方传入；query/hints 供确定性映射与 NL 路径）。 */
    public GateDecision decide(String query, Map<String, Object> hints, Map<String, Object> constraintSpec,
                               StructQueryIntentService.Mode mode) {
        if (mode == StructQueryIntentService.Mode.OFF || mode == null) {
            return new GateDecision(Decision.LEGACY, null, "mode_off");
        }
        Optional<StructQuerySpec> deterministic = SpecFromConstraint.of(constraintSpec);
        if (deterministic.isPresent()) {
            return new GateDecision(Decision.DIRECT_SPEC, deterministic.get(), "deterministic_spec");
        }
        if (mode == StructQueryIntentService.Mode.SHADOW) {
            return new GateDecision(Decision.NL, null, "shadow_nl_probe");
        }
        // ENFORCE 下按策略分流（确定性映射不可表达才走到这里=NL 面）
        if (policy.aggregate()) {
            return new GateDecision(Decision.FACTS, null, "policy_aggregate");
        }
        if (policy.listOrdered() || policy.listCompleteFilter()) {
            return policy.listOrdered()
                    ? new GateDecision(Decision.REPLACE, null, "policy_list_ordered")
                    : new GateDecision(Decision.FILTER_THEN_RANK, null, "policy_list_complete_filter");
        }
        return new GateDecision(Decision.FALLBACK, null, "policy_all_off");
    }
}
