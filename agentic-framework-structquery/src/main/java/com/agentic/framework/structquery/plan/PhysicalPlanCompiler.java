package com.agentic.framework.structquery.plan;

import com.agentic.framework.structquery.schema.SchemaCatalog;

/** CW-C2b：物理计划编译端口（LogicalPlan → PhysicalPlan；实现零 Spring）。 */
public interface PhysicalPlanCompiler {

    boolean supports(SchemaCatalog catalog, LogicalPlan plan);

    PhysicalPlan compile(SchemaCatalog catalog, LogicalPlan plan);
}
