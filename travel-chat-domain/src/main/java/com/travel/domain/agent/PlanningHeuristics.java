package com.travel.domain.agent;

import com.agentic.framework.workflow.supervisor.IntentHeuristics;
import com.travel.common.config.ChatWordLists;
import com.travel.common.prompt.Markers;
import org.springframework.stereotype.Component;

import static com.travel.common.util.AgentOutputUtils.containsAny;

/**
 * M6-57/T9 Step1ï¼è§å/åé¡¾å¯åå¼å¤å®ï¼BK-6d/R17ï¼èª agentic-framework-workflow è¿ï¼åé»è¾éå­ï¼
 * å¥çº¦è§ {@link IntentHeuristics}ï¼ã
 *
 * <p>M18-1 èµ·è¯è¡¨åæºï¼travel.chat.word-lists.heuristicsï¼ï¼æ¬ç±»åªä¿çå¤å®ç®æ³ï¼
 * ä¸ ChatIntentClassifier çæå¾è¯è¡¨è¯­ä¹äºè¡¥ï¼å¿åå¹¶ä¸ºåä¸è¡¨â—è§ M6-55 Batch 2 è¾©è¯ç»è®ºã</p>
 */
@Component
public class PlanningHeuristics implements IntentHeuristics {

    private final ChatWordLists wordLists;

    public PlanningHeuristics(ChatWordLists wordLists) {
        this.wordLists = wordLists;
    }

    @Override
    public boolean looksLikePlanningRequest(String userInput) {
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

    /** åãå½åé®é¢ãmarker ä¹åçå°¾æ®µï¼æ  marker ç¨å¨æï¼ã */
    private static String tailQuestion(String userInput) {
        int idx = userInput.lastIndexOf(Markers.CURRENT_QUESTION);
        return idx >= 0 ? userInput.substring(idx) : userInput;
    }
}
