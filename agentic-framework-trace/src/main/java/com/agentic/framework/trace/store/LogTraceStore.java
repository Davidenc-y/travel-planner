package com.agentic.framework.trace.store;

import com.agentic.framework.trace.spi.TraceSpan;
import com.agentic.framework.trace.spi.TraceStore;
import lombok.extern.slf4j.Slf4j;

/**
 * 日志降级存储（BK-5b：契约升格 save(TraceSpan)，原 AgentTrace 日志参数逐字换源 span）。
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
