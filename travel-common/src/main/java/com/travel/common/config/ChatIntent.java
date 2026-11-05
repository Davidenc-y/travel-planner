package com.travel.common.config;

/**
 * 对话意图（F85 第二步，入口意图分类）。
 *
 * <p>PLANNING/REFINE → Supervisor 全图；RECALL → 轻量回顾管线；
 * PROFILE/CHAT/FUNCTIONAL → 直答（不触发 supervisor 与知识预检索）。</p>
 */
public enum ChatIntent {
    PLANNING, REFINE, RECALL, PROFILE, CHAT, FUNCTIONAL,
    /** CL-E1：精确约束意图（总闸 travel.precise-constraint.enabled=false 观测期：
     *  触发词命中仅 trace 观测列零路由；开闸=硬路由走约束检索管线，下批接线）。 */
    PRECISE_CONSTRAINT
}
