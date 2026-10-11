package com.agentic.framework.trace.store;

import com.agentic.framework.trace.spi.TraceSpan;
import com.agentic.framework.trace.spi.TraceStore;
import lombok.extern.slf4j.Slf4j;

/**
 * æ¥å¿éçº§å­å¨ï¼BK-5bï¼å¥çº¦åæ ¼ save(TraceSpan)ï¼å AgentTrace æ¥å¿åæ°éå­æ¢æº spanï¼ã
 */
@Slf4j
public class LogTraceStore implements TraceStore {

    @Override
    public void save(TraceSpan span) {
        log.info("[AgentTrace][log-store] requestId={}, type={}, path={}, durationMs={}, tokens={}, status={}",
                span.getRequestId(), span.getTraceType(), span.getPath(), span.getDurationMs(),
                span.getTotalTokens(), span.getStatus());
    }
}
