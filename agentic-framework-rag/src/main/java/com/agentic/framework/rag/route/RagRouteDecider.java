package com.agentic.framework.rag.route;

import lombok.extern.slf4j.Slf4j;

import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * BU-9b（R25 二层上浮）：RAG auto 路由决策器——llm 直判+启发式兜底词表参数+
 * 墙钟预算。supervisor 层（alibaba ReactAgent 绑定）留业务；本类仅依赖
 * spring-ai ChatModel 的直判函数面（业务以方法引用注入，rag pom 零新依赖）。
 *
 * <p>heuristicRoute 如实化（S-A1/A-3 背离修复）：业务现状=恒 hybrid 常量
 * （javadoc 描述三分支但实现退化——naive 单路 BM25 绕开门控实证后有意收窄）。
 * 本决策器把 gating 参数化：{@link Mode#HYBRID_ONLY}（缺省=保现行为逐字节等价）
 * 与 {@link Mode#KEYWORD_GATED}（恢复词形三分支参数化形态，simple 分支也过
 * gating——与缺省等价时仅 naive 单路差异点显式可控）。</p>
 */
@Slf4j
public class RagRouteDecider {

    /** 启发式门控形态（缺省 HYBRID_ONLY=业务现状恒 hybrid 保真） */
    public enum Mode { HYBRID_ONLY, KEYWORD_GATED }

    /** 决策输入：词表参数（启发式兜底词表——业务词表经构造注入，框架零业务词） */
    public record Heuristics(
            Set<String> structuredMarkers,
            Set<String> naiveFriendlyKeywords,
            Set<String> selfRagTriggers,
            Set<String> correctiveTriggers,
            String hybridType,
            String naiveType,
            String selfRagType,
            String correctiveRagType,
            boolean allowNaiveSimple) {

        /** gated 保真形态：simple 分支同样收敛 hybrid（S-A1/A-3 缺省） */
        public static Heuristics hybridOnly(String hybridType) {
            return new Heuristics(Set.of(), Set.of(), Set.of(), Set.of(),
                    hybridType, "naive", "self_rag", "corrective_rag", false);
        }

        /** 显式放行 naive simple 分支的参数化形态（历史 pre-S-A1 行为，需显式开启） */
        public static Heuristics naiveAllowed(Set<String> structuredMarkers,
                Set<String> naiveFriendlyKeywords, String hybridType, String naiveType) {
            return new Heuristics(structuredMarkers, naiveFriendlyKeywords,
                    Set.of(), Set.of(), hybridType, naiveType,
                    "self_rag", "corrective_rag", true);
        }

        /** 兼容 BU-9b 旧五参测试/直构面；新四策略使用规范构造器。 */
        public Heuristics(Set<String> structuredMarkers,
                          Set<String> naiveFriendlyKeywords,
                          String hybridType, String naiveType,
                          boolean allowNaiveSimple) {
            this(structuredMarkers, naiveFriendlyKeywords, Set.of(), Set.of(),
                    hybridType, naiveType, "self_rag", "corrective_rag", allowNaiveSimple);
        }
    }

    private final Mode mode;
    private final Heuristics heuristics;
    /** llm 直判函数（可空=纯启发式；输入查询原文，输出策略类型） */
    private final Function<String, String> llmJudge;
    /** llm 直判墙钟预算 ms（超时/异常→启发式兜底；0=禁用 llm 直判） */
    private final long llmBudgetMs;

    public RagRouteDecider(Mode mode, Heuristics heuristics,
                           Function<String, String> llmJudge, long llmBudgetMs) {
        this.mode = mode == null ? Mode.HYBRID_ONLY : mode;
        this.heuristics = heuristics == null ? Heuristics.hybridOnly("hybrid") : heuristics;
        this.llmJudge = llmJudge;
        this.llmBudgetMs = llmBudgetMs;
    }

    /** 现状保真构造：HYBRID_ONLY+纯启发式（等价业务 heuristicRoute 恒 hybrid） */
    public static RagRouteDecider hybridOnly() {
        return new RagRouteDecider(Mode.HYBRID_ONLY, Heuristics.hybridOnly("hybrid"), null, 0);
    }

    /**
     * auto 路由决策：llm 直判（预算内）→ 启发式兜底。
     *
     * @return 策略类型（调用方按注册表路由）
     */
    public String decide(String query, long deadlineAtMillis) {
        if (llmJudge != null && llmBudgetMs > 0) {
            long now = System.currentTimeMillis();
            if (deadlineAtMillis <= 0 || now < deadlineAtMillis) {
                try {
                    String judged = llmJudge.apply(query);
                    if (judged != null && !judged.isBlank()) {
                        return judged.trim();
                    }
                } catch (Exception e) {
                    log.warn("[RagRouteDecider] llm 直判异常，启发式兜底: {}", e.getMessage());
                }
            }
        }
        return decideHeuristic(query);
    }

    /** 启发式决策（词表参数化+门控形态参数化） */
    public String decideHeuristic(String query) {
        if (mode == Mode.HYBRID_ONLY) {
            // 缺省=业务现状（恒 hybrid；S-A1/A-3 有意退化的参数化保真）
            return heuristics.hybridType();
        }
        String q = query == null ? "" : query.toLowerCase();
        if (matchesAny(q, heuristics.selfRagTriggers())) {
            return heuristics.selfRagType();
        }
        if (matchesAny(q, heuristics.correctiveTriggers())) {
            return heuristics.correctiveRagType();
        }
        for (String marker : heuristics.structuredMarkers()) {
            if (q.contains(marker.toLowerCase())) {
                return heuristics.hybridType();
            }
        }
        int hits = 0;
        for (String kw : heuristics.naiveFriendlyKeywords()) {
            if (q.contains(kw.toLowerCase())) {
                hits++;
            }
        }
        // simple 分支（≤2 词形命中）：gating 旗缺省 false=收敛 hybrid（S-A1/A-3 保真）；
        // allowNaiveSimple=true 才恢复 naive（历史 pre-S 行为显式可控）
        int terms = q.trim().isEmpty() ? 0 : q.trim().split("\\s+").length;
        boolean simple = hits >= 1 && hits <= 2 && terms <= 2;
        if (simple && heuristics.allowNaiveSimple()) {
            return heuristics.naiveType();
        }
        return heuristics.hybridType();
    }

    private static boolean matchesAny(String query, Set<String> triggers) {
        if (triggers == null) {
            return false;
        }
        for (String trigger : triggers) {
            if (trigger != null && !trigger.isBlank()
                    && query.contains(trigger.toLowerCase())) {
                return true;
            }
        }
        return false;
    }

    /** 便捷面：注册表路由适配（types=可用策略类型集；未收录回落 hybrid 缺省） */
    public String decideWithin(String query, Set<String> availableTypes, long deadlineAtMillis) {
        String picked = decide(query, deadlineAtMillis);
        if (availableTypes != null && !availableTypes.contains(picked) && availableTypes.contains("hybrid")) {
            log.info("[RagRouteDecider] 决策 {} 不在可用集，回落 hybrid", picked);
            return "hybrid";
        }
        return picked;
    }

    public Mode mode() {
        return mode;
    }

    public Map<String, String> describe() {
        return Map.of("mode", mode.name(), "llmJudge", String.valueOf(llmJudge != null),
                "llmBudgetMs", String.valueOf(llmBudgetMs));
    }
}
