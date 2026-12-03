package com.agentic.framework.structquery.policy;

import com.agentic.framework.structquery.exec.QueryAuditRecord;

/** CW-C4：结构化查询审计策略端口（QueryAuditPort 继承本端口保留一版别名）。 */
@FunctionalInterface
public interface Auditor {

    void audit(QueryAuditRecord record);
}
