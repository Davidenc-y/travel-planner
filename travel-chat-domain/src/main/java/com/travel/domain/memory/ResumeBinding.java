package com.travel.domain.memory;

/** CM-A7：一次规划轮的台账绑定（会话+幂等键+种子产物）。不可变。 */
public record ResumeBinding(String sessionId, String clientMessageId, java.util.Map<String, String> seed) {
    public ResumeBinding { seed = java.util.Map.copyOf(seed); }
}
