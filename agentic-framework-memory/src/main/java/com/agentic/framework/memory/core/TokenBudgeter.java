package com.agentic.framework.memory.core;

/**
 * Token 估算/截断纯函数单源（CA-3a，E-129：全仓 token 换算唯一入口——禁止再新增
 * 任何第三处字符/token 换算实现）。
 *
 * <p>系数与结构参数全参数化；各消费点以宿主参数调用即逐字节复现宿主旧口径
 * （两个既有活口径的累加语义互异，本类按各自祖先实现同构保真，不作跨口径统一）：
 * estimate=整数累加器逐字符复合赋值加权重（int 复合赋值语义：非整数权重零头
 * 逐字符截断，非浮点累加）；truncate=double 成本累加+预算下限/保留尾/截断标记。
 * 零 Spring 注解、零业务词表零业务键。</p>
 */
public final class TokenBudgeter {

    private TokenBudgeter() {
    }

    /**
     * token 估算（宿主 estimate 口径同构）：null/空=0；逐字符按 CJK 与其他两档
     * 权重复利加到整数累加器（int 复合赋值：权重零头逐字符截断），结尾 ceil。
     */
    public static int estimate(String text, double cjkWeight, double otherWeight) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int tokens = 0;
        for (int i = 0; i < text.length(); i++) {
            tokens += isCjk(text.charAt(i)) ? cjkWeight : otherWeight;
        }
        return (int) Math.ceil(tokens);
    }

    /**
     * 按 token 预算截断（宿主 truncate 口径同构）：null/空白/未超预算原样返回；
     * 预算=max(budgetFloor, maxTokens-reserve)；double 成本累加超预算断停；
     * 截点=max(idx, min(minTail, len))，尾部拼接 clipMark（宿主标记自带前置换行）。
     */
    public static String truncate(String text, int maxTokens,
                                  double cjkWeight, double otherWeight,
                                  int budgetFloor, int reserve, int minTail,
                                  String clipMark) {
        if (text == null || text.isBlank() || estimate(text, cjkWeight, otherWeight) <= maxTokens) {
            return text;
        }
        int budget = Math.max(budgetFloor, maxTokens - reserve);
        double cost = 0;
        int idx = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            cost += isCjk(c) ? cjkWeight : otherWeight;
            if (cost > budget) {
                break;
            }
            idx = i + 1;
        }
        return text.substring(0, Math.max(idx, Math.min(minTail, text.length()))) + clipMark;
    }

    /** CJK 三区块判定（统一表意文字/兼容表意/扩展 A——文字面分类，中立）。 */
    static boolean isCjk(char c) {
        Character.UnicodeBlock b = Character.UnicodeBlock.of(c);
        return b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                || b == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS
                || b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A;
    }
}
