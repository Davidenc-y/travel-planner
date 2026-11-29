package com.travel.domain.agent.render;
import com.travel.domain.agent.executors.SupervisorGraphExecutor;
import com.travel.domain.agent.executors.SupervisorStreamExecutor;
import com.travel.domain.agent.executors.AbstractSupervisorExecutor;
import com.travel.domain.agent.executors.DirectAnswerExecutor;
import com.travel.domain.agent.executors.StreamRouteSupport;
import com.travel.domain.agent.render.SupervisorResponseFormatter;
import com.travel.domain.agent.render.SupervisorResponseSupport;
import com.travel.domain.agent.render.SectionLabels;
import com.travel.domain.agent.guard.QuotaShortCircuitInterceptor;
import com.travel.domain.agent.guard.RateLimitDegradeInterceptor;
import com.travel.domain.agent.guard.CircuitExemptions;
import com.travel.domain.agent.support.PlanningHeuristics;
import com.travel.domain.agent.support.DestinationContext;
import com.travel.domain.agent.support.DoneKeys;
import com.agentic.framework.core.content.UserFence;
import com.travel.domain.agent.support.DegradeMarkers;
import com.travel.domain.agent.TravelSupervisorAgent;
import com.travel.domain.agent.AbstractReactSubAgent;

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
        return com.travel.domain.agent.render.SupervisorResponseSupport.toText(value);
    }

    @Override
    public int textLen(String text) {
        return text == null ? 0 : text.length();
    }
}
