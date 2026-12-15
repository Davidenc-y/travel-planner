package com.travel.common.constant;

/** CY-E5 op2：预算超支判定比值单源（SupervisorGraphExecutor/TravelWorkflowBuilder 共用）。 */
public final class BudgetPolicy {
    private BudgetPolicy() { }
    public static final double OVERRUN_RATIO = 1.2;
}
