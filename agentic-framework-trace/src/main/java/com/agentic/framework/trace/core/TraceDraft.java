package com.agentic.framework.trace.core;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * è¿½æº¯èç¨¿æ¶éå¨ï¼BK-5bï¼æ¿ä»£ Holder åé¨ç AgentTrace å®ä½èç¨¿ââE-92ï¼fw ä¸åè§¦ com.travel.common å®ä½ï¼ã
 *
 * <p>å­æ®µä¸ AgentTrace ååå setter/getterï¼è°ç¨æ¹ï¼holder.trace.setXxxï¼é¶æ¹å¨ï¼å¿«ç§è¾¹çç» Holder.snapshot() ä¸æ¬¡æå TraceSpanã</p>
 */
@Data
public class TraceDraft {

    private String requestId;
    private LocalDateTime startTime;
    private String traceType;
    private String endpoint;
    private String modelName;
    private Long userId;
    private String sessionId;
    private Integer outputLength;
    /** begin æ¶æ è®°ï¼RUNNINGï¼ï¼ç»æ status ç» snapshot åæ°ä¼ éï¼æ¬å­æ®µä¸ºåè¡ä¸ºä¿ç */
    private String status;
}
