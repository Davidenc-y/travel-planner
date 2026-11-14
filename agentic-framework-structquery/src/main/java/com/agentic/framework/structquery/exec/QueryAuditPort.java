package com.agentic.framework.structquery.exec;

import com.agentic.framework.structquery.model.StructQueryResult;
import com.agentic.framework.structquery.model.StructQuerySpec;

/** CN-D4b：审计 SPI（业务适配写 t_agent_trace traceType=structquery——D6 接线）。 */
public interface QueryAuditPort {

    void audit(StructQuerySpec spec, StructQueryResult result, long costMs);
}
