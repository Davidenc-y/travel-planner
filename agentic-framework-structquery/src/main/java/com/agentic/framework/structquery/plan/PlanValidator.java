package com.agentic.framework.structquery.plan;

import com.agentic.framework.structquery.schema.SchemaCatalog;

/** CW-C2a：计划校验端口（复用 SpecValidator 校验面 + 计划结构不变量）。 */
public interface PlanValidator {

    void validate(SchemaCatalog catalog, LogicalPlan plan);
}
