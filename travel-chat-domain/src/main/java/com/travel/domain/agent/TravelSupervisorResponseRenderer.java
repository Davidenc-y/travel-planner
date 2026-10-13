package com.travel.domain.agent;

import com.agentic.framework.workflow.supervisor.SupervisorResponseRenderer;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * BM-3（R17 协议）：{@link SupervisorResponseRenderer} 业务承接实现——委托迁入本模块的
 * {@link SupervisorResponseSupport} 静态面（中文标签/业务键/grounding 注记随数据归属落位）；
 * 宿主运行时常驻并让框架缺省 no-op 让位（@ConditionalOnMissingBean）。
 */
@Component
public class TravelSupervisorResponseRenderer implements SupervisorResponseRenderer {

    /** BN-2（G-BN2）：段键映射逐字迁出自框架 SupervisorTraceSupport——LinkedHashMap 保序
     *  （迭代序=trace path 追加序，ns=travel 下逐字节等价锚）。 */
    @Override
    public Map<String, String> segmentKeys() {
        Map<String, String> keys = new LinkedHashMap<>();
        keys.put("preference", "preference_analysis");
        keys.put("attractions", "attraction_filter");
        keys.put("routePlan", "route_arrangement");
        keys.put("budgetEstimate", "budget_estimation");
        return keys;
    }

    @Override
    public String toText(Object value) {
        return SupervisorResponseSupport.toText(value);
    }

    @Override
    public int textLen(String text) {
        return text == null ? 0 : text.length();
    }
}
