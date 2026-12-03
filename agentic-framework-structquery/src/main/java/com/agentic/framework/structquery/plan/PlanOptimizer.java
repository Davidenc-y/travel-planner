package com.agentic.framework.structquery.plan;

import com.agentic.framework.structquery.schema.SchemaCatalog;

/** CW-C3：逻辑计划优化端口（下推决策：memory-only 谓词剥离至 PostFilter）。 */
public interface PlanOptimizer {

    LogicalPlan optimize(SchemaCatalog catalog, LogicalPlan plan);
}
