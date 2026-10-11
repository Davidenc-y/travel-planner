package com.agentic.framework.rag.core;

/**
 * BE-7：门控裁决结果（附录 A 四值裁决 PASS/ABSTAIN/LOW_CONFIDENCE/DEGRADE + reason）。
 */
public record GateVerdict(Decision decision, String reason) {

    /** 附录 A 四值裁决。 */
    public enum Decision { PASS, ABSTAIN, LOW_CONFIDENCE, DEGRADE }
}
