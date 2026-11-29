package com.travel.domain.agent.support;
import com.travel.domain.agent.executors.SupervisorGraphExecutor;
import com.travel.domain.agent.executors.SupervisorStreamExecutor;
import com.travel.domain.agent.executors.AbstractSupervisorExecutor;
import com.travel.domain.agent.executors.DirectAnswerExecutor;
import com.travel.domain.agent.executors.StreamRouteSupport;
import com.travel.domain.agent.render.SupervisorResponseFormatter;
import com.travel.domain.agent.render.TravelSupervisorResponseRenderer;
import com.travel.domain.agent.render.SupervisorResponseSupport;
import com.travel.domain.agent.render.SectionLabels;
import com.travel.domain.agent.guard.QuotaShortCircuitInterceptor;
import com.travel.domain.agent.guard.RateLimitDegradeInterceptor;
import com.travel.domain.agent.guard.CircuitExemptions;
import com.travel.domain.agent.support.PlanningHeuristics;
import com.travel.domain.agent.support.DestinationContext;
import com.agentic.framework.core.content.UserFence;
import com.travel.domain.agent.support.DegradeMarkers;
import com.travel.domain.agent.TravelSupervisorAgent;
import com.travel.domain.agent.AbstractReactSubAgent;

/**
 * CN-F1：业务侧 doneExtras 键名常量单源（框架 ChatStreamResult.itineraryId() 退役后，
 * doneExtras("itineraryId") 的 JSON 路径消费键名由业务侧持有）。
 *
 * <p>键值="itineraryId"（T-2 契约键不变——SSE done 帧/JSON 路径字节面不变）。</p>
 */
public final class DoneKeys {

    public static final String ITINERARY_ID = "itineraryId";

    private DoneKeys() {
    }
}
