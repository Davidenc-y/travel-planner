package com.travel.domain.pipeline;

/** R7.1：管线步骤统一契约（接口先行）。
 *  CJ-B3（CI 设计A阶段一）：自 travel-memory/pipeline 迁入本包（八步实现类同包，
 *  修复"接口在 memory、实现在 chat-domain"分层错位）；新增 execute 统一签名。
 *  CJ-B4 收编期原公共方法保持 public 不降级（编排器默认关=旧串调仍是生产路径）。 */
public interface ChatPipelineStep {

    /** 步骤顺序（升序执行）。 */
    int order();

    /** 步骤开关（默认启用）。 */
    default boolean enabled() { return true; }

    /** CJ-B3：步骤执行——委托各自原公共方法，返回回写产物后的新上下文（wither 式拷贝）。
     *  分期披露（P0 台账）：方案骨架为抽象方法，但 B3 试点仅 Guard/Intent 两步落地、
     *  其余六步=B4 收编——抽象方法令六未收编步编译断（run1 实锚）。改 default 棘轮：
     *  未收编步意外经编排面调用即响亮 fail-fast；B4 全收编后六步 @Override 自然替换。 */
    default ChatPipelineContext execute(ChatPipelineContext ctx) {
        throw new UnsupportedOperationException(
                getClass().getSimpleName() + " 尚未 CJ-B4 收编（execute 未实现）");
    }
}
