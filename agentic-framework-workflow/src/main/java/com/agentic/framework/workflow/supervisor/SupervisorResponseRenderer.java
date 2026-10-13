package com.agentic.framework.workflow.supervisor;

/**
 * BM-3（R17 协议/E-100）：Supervisor 回答文本渲染中性接口——框架仅持契约，
 * 业务实现（中文标签/业务键/grounding 注记）由 chat-domain 承接
 * （{@code TravelSupervisorResponseRenderer}），缺省 no-op 由
 * FrameworkWorkflowAutoConfiguration 注册（宿主运行时业务实现常驻让位）。
 */
public interface SupervisorResponseRenderer {

    /** 安全提取 state 值文本（Optional/AssistantMessage/String 解包；缺省 no-op=空串） */
    String toText(Object value);

    /** 文本长度（null 安全；缺省 no-op=0） */
    int textLen(String text);

    /**
     * BN-2（G-BN2/E-100 边界终审）：段键映射业务知识钩子——state 段键 → trace path 段键。
     * 缺省空 map=框架退化仅 supervisor 段（无业务键知识）；宿主运行时由业务实现承载同映射
     * （ns=travel 下 trace path 输出逐字节不变，等价断言锚）。
     */
    default java.util.Map<String, String> segmentKeys() {
        return java.util.Map.of();
    }
}
