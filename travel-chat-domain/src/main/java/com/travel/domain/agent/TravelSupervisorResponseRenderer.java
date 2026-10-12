package com.travel.domain.agent;

import com.agentic.framework.workflow.supervisor.SupervisorResponseRenderer;
import org.springframework.stereotype.Component;

/**
 * BM-3（R17 协议）：{@link SupervisorResponseRenderer} 业务承接实现——委托迁入本模块的
 * {@link SupervisorResponseSupport} 静态面（中文标签/业务键/grounding 注记随数据归属落位）；
 * 宿主运行时常驻并让框架缺省 no-op 让位（@ConditionalOnMissingBean）。
 */
@Component
public class TravelSupervisorResponseRenderer implements SupervisorResponseRenderer {

    @Override
    public String toText(Object value) {
        return SupervisorResponseSupport.toText(value);
    }

    @Override
    public int textLen(String text) {
        return text == null ? 0 : text.length();
    }
}
