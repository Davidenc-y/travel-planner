package com.travel.domain.constraint;

import com.agentic.framework.structquery.model.StructQuerySpec;

import java.util.Map;
import java.util.Optional;

/** CW-C5a → CX-C7：结构化查询决策门——两阶段（decide=取数路径；settle=消费方式）。
 *  E5/E6：聚合意图门 + DIRECT_SPEC 补全 + classifyKind 包级单源。 */
public class StructQueryGate {

    /** CX-C7：决策种类（NL→NL_PROBE 拆分；取数路径 vs 消费方式分离）。 */
    public enum Decision {
        LEGACY, DIRECT_SPEC, NL_PROBE, FACTS, REPLACE, FILTER_THEN_RANK, VERIFY, FALLBACK
    }

    /** CX-C7：应答种类（classifyKind 单源输出）。 */
    public enum Kind {
        AGGREGATE, ORDERED_LIST, COMPLETE_LIST, TRUNCATED_LIST
    }

    /** CX-C7：阶段一决策（拿到应答前：走哪条取数路径）。 */
    public record GateDecision(Decision decision, StructQuerySpec spec, String reason) {}

    /** CX-C7：阶段二结算（拿到应答后：kind × 策略 → 消费方式）。 */
    public record Settlement(Decision decision, Kind kind, String reason) {}


    private final EnforcePolicy policy;

    public StructQueryGate(EnforcePolicy policy) {
        this.policy = policy;
    }

    /** CX-C7：阶段一（拿到应答前）：只决定"走哪条取数路径"，不再预判消费方式。 */
    public GateDecision decide(String query, java.util.Map<String, Object> hints,
                               java.util.Map<String, Object> constraintSpec,
                               StructQueryIntentService.Mode mode, boolean aggregateIntent) {
        if (mode == null || mode == StructQueryIntentService.Mode.OFF) {
            return new GateDecision(Decision.LEGACY, null, "mode_off");
        }
        Optional<StructQuerySpec> deterministic = SpecFromConstraint.of(constraintSpec);
        if (deterministic.isPresent()) {
            return new GateDecision(Decision.DIRECT_SPEC, deterministic.get(), "deterministic_spec");
        }
        if (mode == StructQueryIntentService.Mode.SHADOW) {
            return new GateDecision(Decision.NL_PROBE, null, "shadow_nl_probe");
        }
        if (policy.aggregate() && aggregateIntent) {
            return new GateDecision(Decision.NL_PROBE, null, "aggregate_intent");
        }
        if (policy.listOrdered() || policy.listCompleteFilter()) {
            return new GateDecision(Decision.NL_PROBE, null, "list_policy");
        }
        return new GateDecision(Decision.FALLBACK, null, "policy_all_off");
    }

    /** CX-C7：阶段二（拿到应答后）：kind × 策略 → 消费方式；任何不满足 → FALLBACK（回退既有链，只计数）。 */
    public Settlement settle(java.util.Map<String, Object> answer) {
        Kind kind = StructQueryIntentService.classifyKind(answer);
        boolean complete = !java.lang.Boolean.FALSE.equals(answer.get("complete"))
                && !java.lang.Boolean.TRUE.equals(answer.get("truncated"));
        return switch (kind) {
            case AGGREGATE ->
                policy.aggregate()
                    ? new Settlement(Decision.FACTS, kind, "aggregate_ok")
                    : new Settlement(Decision.FALLBACK, kind, "aggregate_policy_off");
            case ORDERED_LIST ->
                (policy.listOrdered() && complete)
                    ? new Settlement(Decision.REPLACE, kind, "ordered_ok")
                    : new Settlement(Decision.FALLBACK, kind, "ordered_not_allowed");
            case TRUNCATED_LIST ->
                policy.verifyOnTruncated()
                    ? new Settlement(Decision.VERIFY, kind, "truncated_verify")
                    : new Settlement(Decision.FALLBACK, kind, "truncated_fallback");
            default ->
                (policy.listCompleteFilter() && complete)
                    ? new Settlement(Decision.FILTER_THEN_RANK, kind, "complete_ok")
                    : new Settlement(Decision.FALLBACK, kind, "complete_not_allowed");
        };
    }
}
