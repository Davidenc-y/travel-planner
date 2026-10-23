package com.agentic.framework.core.content;

import java.util.List;
import java.util.function.ToLongFunction;

/**
 * 预算兜底组装静态工具（BZ-1g，R7-1 实码校正形态）：梯级=换输入参数重新组装
 * （非变换上次结果）；逐级降编，全超限返回末级结果（不抛）。
 *
 * <p>中立性：预算/成本函数/梯级全部调用方注入，零业务词零业务键。</p>
 */
public final class BudgetedComposer {

    private BudgetedComposer() {
    }

    /**
     * 梯级：{@code applicable()=false} 表示本级不适用（业务可先打日志再返回 false=打日志后跳过）；
     * {@code reassemble()} 为换输入重新组装。
     */
    public interface Level<T> {

        boolean applicable();

        T reassemble();
    }

    /**
     * 首级无条件直通（L0）；超出预算时按序取首个适用级重新组装，仍超则继续下一适用级；
     * 预算内即停；梯级耗尽仍超限=返回末级结果。
     */
    public static <T> T compose(long budget, ToLongFunction<T> cost, List<Level<T>> ladder) {
        if (ladder == null || ladder.isEmpty()) {
            throw new IllegalArgumentException("ladder must not be empty");
        }
        T current = ladder.get(0).reassemble();
        for (int i = 1; i < ladder.size() && cost.applyAsLong(current) > budget; i++) {
            Level<T> level = ladder.get(i);
            if (!level.applicable()) {
                continue;
            }
            current = level.reassemble();
        }
        return current;
    }
}
