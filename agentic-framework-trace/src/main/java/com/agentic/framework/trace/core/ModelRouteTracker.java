package com.agentic.framework.trace.core;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * M7 Batch 2：实际路由模型追踪（requestId → model）。
 *
 * <p>图流路径由 {@code ModelRouteInterceptor} 在模型调用线程记录，direct 路径由
 * ChatService 包裹捕获；AgentTraceCollector.end 消费（take）后写入 t_agent_trace.model_name。
 * 与 TokenUsageInterceptor 同为 requestId 侧信道，不依赖线程局部性。</p>
 */
public class ModelRouteTracker {

    private final ConcurrentMap<String, String> routed = new ConcurrentHashMap<>();

    /** BU-14 顺带：容量阀值兜底（超限整清——同族 TtftChannel 形态；防 take 缺失泄漏无界增长） */
    private static final int MAX_ENTRIES = 1024;

    public void record(String requestId, String model) {
        if (requestId == null || model == null) {
            return;
        }
        if (routed.size() >= MAX_ENTRIES) {
            routed.clear();
        }
        routed.put(requestId, model);
    }

    /** 取出并清理（追溯结束时消费）。 */
    public String take(String requestId) {
        return requestId == null ? null : routed.remove(requestId);
    }
}
