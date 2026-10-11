package com.agentic.framework.trace.store;

import com.travel.common.entity.trace.AgentTrace;
import com.agentic.framework.trace.spi.TraceStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

/** 日志降级存储（无表/关表环境） */
@Slf4j
public class LogTraceStore implements TraceStore {
    @Override
    public void save(AgentTrace trace) {
        log.info("[AgentTrace][log-store] requestId={}, type={}, path={}, durationMs={}, tokens={}, status={}",
                trace.getRequestId(), trace.getTraceType(), trace.getCallPath(),
                trace.getDurationMs(), trace.getTokenTotal(), trace.getStatus());
    }
}
