package com.agentic.framework.rag;

/**
 * BE-7：门控裁决 SPI——方案附录 A 注释行"judge(ctx)->GateVerdict(PASS/ABSTAIN/LOW_CONFIDENCE/DEGRADE, reason)"
 * 的最小契约化（ctx 类型附录未定义，最小实现=GateContext 载体）。
 */
public interface GatePolicy {
    /** 对检索产物做通过/弃答/低信/降级裁决。 */
    GateVerdict judge(GateContext ctx);
}
