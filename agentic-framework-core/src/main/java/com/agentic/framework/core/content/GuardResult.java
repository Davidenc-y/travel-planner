package com.agentic.framework.core.content;

/** 防护判定结果（BZ-1b 直迁，签名与宿主原 record 逐字节等价）；中立性：纯 record 零注解。 */
public record GuardResult(boolean allowed, String reason) {

    public static GuardResult allow() {
        return new GuardResult(true, null);
    }

    public static GuardResult deny(String reason) {
        return new GuardResult(false, reason);
    }
}
