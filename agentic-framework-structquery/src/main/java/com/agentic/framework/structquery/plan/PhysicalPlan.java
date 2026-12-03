package com.agentic.framework.structquery.plan;

import java.util.List;

/** CW-C2b：物理计划（SQL 段 + 绑定 + 内存后过滤残留 + 完备性 + 排序描述）。 */
public record PhysicalPlan(String sqlStage, List<Object> bindings,
                           List<LogicalPlan.Predicate> postStage, boolean complete,
                           String ordering) {
}
