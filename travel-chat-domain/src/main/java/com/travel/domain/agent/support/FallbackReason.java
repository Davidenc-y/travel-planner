package com.travel.domain.agent.support;

/**
 * CS-C2：兜底原因粗粒度分类（用户可读归因透出；禁止日志级细节外泄——只给类别不给堆栈/内部值）。
 * 文案映射在前端 FALLBACK_REASON_TEXT（集中码表）；兜底正文文案零改动（E2E 逐字锚）。
 */
public enum FallbackReason {
    SAFETY_BLOCKED, DATA_INCOMPLETE, PERMISSION_DENIED, BUDGET_EXCEEDED,
    MODEL_TIMEOUT, MODEL_UNAVAILABLE, RATE_LIMITED, INTERNAL;

    public static FallbackReason classify(Throwable e) {
        if (e == null) {
            return INTERNAL;
        }
        // 分类序=先具体后泛化；字符串判据只认稳定特征词（超时/timeout），
        // 禁按内部错误码值分支（错误码走 SSE error 帧自有通道，不经兜底）
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            String cn = t.getClass().getName();
            String msg = String.valueOf(t.getMessage());
            if (cn.endsWith("TimeoutException") || msg.contains("timeout") || msg.contains("超时")) {
                return MODEL_TIMEOUT;
            }
            if (cn.endsWith("CircuitBreakerOpenException") || cn.contains("Circuit")) {
                return MODEL_UNAVAILABLE;
            }
        }
        return INTERNAL;
    }
}
