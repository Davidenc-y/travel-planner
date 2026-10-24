package com.travel.common.util;

/**
 * M3-5：token 估算与截断工具（HAN=1 / 其他≈0.25 启发式，与既有口径一致）。
 */
public final class TextTokens {

    private TextTokens() {
    }

    /** CA-3a/E-129：薄委托框架 TokenBudgeter 单源（系数 1.0/0.25 宿主同值——
     * int 复合赋值逐字符截断语义在框架侧同构保真，消费方零变化）。 */
    public static int estimate(String text) {
        return com.agentic.framework.memory.core.TokenBudgeter.estimate(text, 1.0, 0.25);
    }
}
