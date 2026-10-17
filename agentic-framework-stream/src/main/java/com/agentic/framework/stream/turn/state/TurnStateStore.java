package com.agentic.framework.stream.turn.state;

import java.util.Map;

/**
 * BU-8：轮次状态存取端口（登记/查询/状态迁移/断点快照存取）。
 * 业务侧以既有 MyBatis 幂等行实现（idem 表+同事务+唯一键兜底）——实现细节不出业务。
 */
public interface TurnStateStore {

    /** 查询登记行状态（无行=ABSENT）。 */
    TurnState find(String clientMessageId);

    /** 登记 PENDING 行（幂等：唯一键兜底并发双发，冲突抛出由实现定义）。 */
    void register(String clientMessageId, String sessionId, Map<String, String> attrs);

    /** 状态迁移（守卫违例抛 {@link TurnTransitionRejectedException}）。 */
    void transition(String clientMessageId, TurnState from, TurnState to, Map<String, String> attrs);

    /** 断点快照存取（已完成步骤集/产出引用等；实现自选载体）。 */
    void saveBreakpoint(String clientMessageId, Map<String, String> snapshot);

    Map<String, String> loadBreakpoint(String clientMessageId);
}
