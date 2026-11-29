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
import com.travel.domain.agent.support.DestinationContext;
import com.travel.domain.agent.support.DoneKeys;
import com.agentic.framework.core.content.UserFence;
import com.travel.domain.agent.support.DegradeMarkers;
import com.travel.domain.agent.TravelSupervisorAgent;
import com.travel.domain.agent.AbstractReactSubAgent;

import com.agentic.framework.workflow.supervisor.IntentHeuristics;
import com.travel.common.config.ChatWordLists;
import com.travel.common.prompt.Markers;
import org.springframework.stereotype.Component;

import static com.travel.common.util.AgentOutputUtils.containsAny;

/**
 * M6-57/T9 Step1：规划/回顾启发式判定（BK-6d/R17：自 agentic-framework-workflow 迁，原逻辑逐字；
 * 契约见 {@link IntentHeuristics}）。
 *
 * <p>M18-1 起词表单源（travel.chat.word-lists.heuristics），本类只保留判定算法；
  * 与 ChatIntentClassifier 的意图词表语义互补，勿合并为同一表——见 M6-55 Batch 2 辩证结论。</p>
 */
@Component
public class PlanningHeuristics implements IntentHeuristics {

    private final ChatWordLists wordLists;

    public PlanningHeuristics(ChatWordLists wordLists) {
        this.wordLists = wordLists;
    }

    @Override
    public boolean looksLikePrimaryIntent(String userInput) {
        if (userInput == null || userInput.isBlank()) {
            return false;
        }
        String q = tailQuestion(userInput);
        return containsAny(q, wordLists.getHeuristics().getPlanning().toArray(new String[0]));
    }

    @Override
    public boolean isRecallQuery(String userInput) {
        if (userInput == null || userInput.isBlank()) {
            return false;
        }
        String q = tailQuestion(userInput);
        boolean recall = containsAny(q, wordLists.getHeuristics().getRecall().toArray(new String[0]));
        boolean change = containsAny(q, wordLists.getHeuristics().getChange().toArray(new String[0]));
        return recall && !change;
    }

    /** 取【当前问题】marker 之后的尾段（无 marker 用全文）。 */
    private static String tailQuestion(String userInput) {
        int idx = userInput.lastIndexOf(Markers.CURRENT_QUESTION);
        return idx >= 0 ? userInput.substring(idx) : userInput;
    }
}
