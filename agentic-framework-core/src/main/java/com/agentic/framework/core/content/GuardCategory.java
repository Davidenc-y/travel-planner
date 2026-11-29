package com.agentic.framework.core.content;

/**
 * CV-F3：防护判定类别（出码面单源——规则理由串保留供日志，不再参与出码比对）。
 */
public enum GuardCategory {
    PROMPT_INJECTION, TOXICITY, VOCAB, PII, OBFUSCATION, INPUT_TOO_LONG
}
