package com.agentic.framework.workflow.supervisor;

/**
 * è§å/åé¡¾å¯åå¼å¤å®å¥çº¦ï¼BK-6d/R17ï¼å®ç° PlanningHeuristics è¿ travel-chat-domainï¼
 * è¯è¡¨æ¶è´¹ï¼ChatWordLists/Markersï¼éå®ç°å¨ä¸å¡ä¾§ï¼è·¯ç±å³ç­å¤å®æ è¯è¡¨ä¾èµï¼ä¿ææ¥å£éæï¼ã
 */
public interface IntentHeuristics {

    /**
     * F77/B4-2ï¼çä¼¼è§åç±»è¯·æ±ï¼é¿åå¯¹ç»åæ¥è¯¢/é²èç­éè§åé®é¢å¤è±ä¸æ¬¡æ´å¾è°ç¨ï¼ã
     */
    boolean looksLikePlanningRequest(String userInput);

    /**
     * F85ï¼åé¡¾ç±»é®é¢å¤å®ï¼åæ´åå¿é¡» falseï¼ã
     */
    boolean isRecallQuery(String userInput);

    /** è·¯ç±å³ç­å½¢å¦ ["agent"] / ["FINISH"] / [] / FINISHï¼ä¸å½ä½æç»åç­ï¼æ è¯è¡¨ï¼å¥çº¦éæï¼ã */
    static boolean looksLikeRoutingDecision(String text) {
        String t = text == null ? "" : text.trim();
        if ("FINISH".equalsIgnoreCase(t) || "[]".equals(t)) {
            return true;
        }
        return t.startsWith("[") && t.endsWith("]");
    }
}
