package com.agentic.framework.structquery.exec;

import com.agentic.framework.structquery.model.StructQueryResult;
import com.agentic.framework.structquery.model.StructQuerySpec;

/** CN-D4b：审计 SPI（业务适配写宿主 trace 表 traceType=structquery——D6 接线）。
 *  CV-C5（op1）：record 面升级——新 {@code audit(QueryAuditRecord)} 为唯一抽象方法
 *  （六路径+成功全覆盖审计载体）；旧 {@code audit(spec,result,cost)} 保留为 default
 *  委托（ofLegacy 转换 → record 面，既有实现零随迁）。 */
public interface QueryAuditPort {

    /** CV-C5（op1）：全路径审计（status ∈ {SUCCESS,REJECTED,RATE_LIMITED,NO_COMPILER,
     *  EXECUTOR_MISSING,TIMEOUT,EXEC_ERROR}）。 */
    void audit(QueryAuditRecord record);

    /** CV-C5（op1）：旧签名保留委托——ofLegacy 转换后落 record 面。 */
    default void audit(StructQuerySpec spec, StructQueryResult result, long costMs) {
        audit(QueryAuditRecord.ofLegacy(spec, result, costMs));
    }
}
