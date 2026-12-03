package com.agentic.framework.structquery.plan;

import com.agentic.framework.structquery.model.StructQuerySpec;
import com.agentic.framework.structquery.schema.SchemaCatalog;

/** CW-C2a：计划构建端口（Spec+catalog → 逻辑计划；实现零 Spring）。 */
public interface PlanBuilder {

    LogicalPlan build(SchemaCatalog catalog, StructQuerySpec spec);
}
