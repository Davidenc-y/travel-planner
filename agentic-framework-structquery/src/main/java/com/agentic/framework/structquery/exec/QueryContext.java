package com.agentic.framework.structquery.exec;

/** CX-C4：执行上下文——限流键 + 审计主体（entity/userId/requestId）。
 *  旧三参 execute 等价于 QueryContext(rateKey, "", null, null)。 */
public record QueryContext(String rateKey, String entity, String userId, String requestId) {}
