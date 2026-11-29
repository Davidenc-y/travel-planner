package com.agentic.framework.core.content;

/** 防护判定结果（BZ-1b 直迁，签名与宿主原 record 逐字节等价）；中立性：纯 record 零注解。 */
public record GuardResult(boolean allowed, String reason, GuardCategory category) {

    public static GuardResult allow() {
        return new GuardResult(true, null, null);
    }

    /** 既有两参 deny（category=null=旧调用面；出码面按 null→40305 兜底）。 */
    public static GuardResult deny(String reason) {
        return new GuardResult(false, reason, null);
    }

    /** CV-F3：带类别 deny（理由串保留供日志，出码按 category 单源映射）。 */
    public static GuardResult deny(GuardCategory category, String reason) {
        return new GuardResult(false, reason, category);
    }

    /** CV-F3：带类别 warn（观测窗放行态——ChatGuardStep 计数面承载）。 */
    public static GuardResult warn(GuardCategory category, String reason) {
        return new GuardResult(true, reason, category);
    }
}
