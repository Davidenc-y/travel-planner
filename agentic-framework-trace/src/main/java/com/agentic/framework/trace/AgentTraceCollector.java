package com.agentic.framework.trace;

import com.agentic.framework.trace.core.TtftChannel;
import com.agentic.framework.trace.core.TraceContext;
import com.agentic.framework.trace.config.TraceProperties;
import com.agentic.framework.async.core.TravelExecutors;
import com.travel.common.entity.trace.AgentTrace;
import com.travel.common.trace.SpanCollector;
import com.agentic.framework.trace.spi.TraceSpan;
import com.agentic.framework.trace.spi.TraceStore;
import org.springframework.beans.factory.annotation.Autowired;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Agent 追溯采集器（F89）：begin/end/fail + 异步批量落库。
 *
 * <p>采集端同步开销仅对象分配与队列入队；落库在后台虚拟线程批量执行，
 * 队列满时丢弃并告警（高可用：不阻塞业务）。</p>
 */
@Slf4j
@RequiredArgsConstructor
public class AgentTraceCollector {

    private final TraceStore traceStore;
    private final TraceProperties properties;
    /** S-B6a：Span 采集（optional 注入，缺省自给=无 bean 也不影响 trace 主流程） */
    private SpanCollector spanCollector = new SpanCollector();

    @Autowired(required = false)
    void setSpanCollector(SpanCollector spanCollector) {
        this.spanCollector = spanCollector;
    }
    // M7：实际路由模型（requestId 侧信道；end 时消费）
    private final ModelRouteTracker modelRouteTracker;

    private LinkedBlockingQueue<AgentTrace> queue;
    private ScheduledExecutorService scheduler;
    private final AtomicLong dropped = new AtomicLong();

    @PostConstruct
    public void init() {
        if (!properties.isEnabled()) {
            log.info("[AgentTrace] 追溯已禁用（travel.trace.enabled=false）");
            return;
        }
        queue = new LinkedBlockingQueue<>(Math.max(1, properties.getBufferSize()));
        // BD-audit1（P0-⑤）：经 TravelExecutors.createScheduled 纳管（守护线程+命名+注册表指标），
        // 语义与原 newSingleThreadScheduledExecutor 等价（core=1 守护调度）
        scheduler = TravelExecutors.createScheduled("agent-trace", 1);
        scheduler.scheduleWithFixedDelay(this::flush, properties.getFlushIntervalMs(),
                properties.getFlushIntervalMs(), TimeUnit.MILLISECONDS);
        log.info("[AgentTrace] 采集器启动: store={}, buffer={}, flush={}ms",
                properties.getStore(), properties.getBufferSize(), properties.getFlushIntervalMs());
    }

    /** 结束一次调用（BI-7 起的旧签名，@Deprecated 薄适配：快照后委托契约面） */
    @Deprecated
    public void end(TraceContext.Holder holder, String status, String errorMsg) {
        if (holder == null) {
            return;
        }
        end(holder.snapshot(status, errorMsg));
    }

    /** BI-7：契约面入口——消费不可变 TraceSpan，填充落库实体并入队 */
    public void end(TraceSpan span) {
        if (!properties.isEnabled() || span == null) {
            return;
        }
        AgentTrace t = new AgentTrace();
        t.setRequestId(span.getRequestId());
        t.setStartTime(span.getStartTime());
        t.setEndTime(span.getEndTime());
        t.setDurationMs(span.getDurationMs());
        t.setTraceType(span.getTraceType());
        t.setEndpoint(span.getEndpoint());
        t.setUserId(span.getUserId());
        t.setSessionId(span.getSessionId());
        t.setOutputLength(span.getOutputLength());
        t.setTokenTotal(safeInt(span.getTotalTokens()));
        t.setTokenPrompt(safeInt(span.getPromptTokens()));
        t.setTokenCompletion(safeInt(span.getCompletionTokens()));
        List<String> path = new ArrayList<>(span.getPath());
        // M9-4/M9-3：观测扩展字段编码进 callPath JSON（不新增 DB 列，后端日志/DB 可查）
        if (span.getChatConflictViolations() != null) {
            path.add("chatConflictViolations=" + span.getChatConflictViolations());
        }
        if (span.getGraphFlowWarnings() != null) {
            path.add("graphFlowWarnings=" + span.getGraphFlowWarnings());
        }
        // M27（S5/E3 观测支撑）：焦点判定与隔离生效编码进 callPath（观测期达标量化数据源）
        if (span.getFocusKind() != null) {
            path.add("focus=" + span.getFocusKind());
        }
        if (Boolean.TRUE.equals(span.getDetourSkipped())) {
            path.add("detourSkip=true");
        }
        t.setCallPath(path.isEmpty() ? null : com.travel.common.util.JsonUtils.toJson(path));
        // M8-2：引用校验与降级观测字段（null 不覆盖）
        if (span.getGroundingRate() != null) {
            t.setGroundingRate(span.getGroundingRate());
        }
        if (span.getGroundingUnmatched() != null) {
            t.setGroundingUnmatched(span.getGroundingUnmatched());
        }
        // M8-6：REFINE 保留性观测字段（null 不覆盖）
        if (span.getRetentionRate() != null) {
            t.setRetentionRate(span.getRetentionRate());
        }
        if (span.getRetentionLost() != null) {
            t.setRetentionLost(span.getRetentionLost());
        }
        String model = modelRouteTracker.take(span.getRequestId());
        if (model != null) {
            t.setModelName(model);
        }
        // S-B6a：Span 树透传（B-4 采集器 drain 取走即清理；无 spans 时 null 不写）
        t.setSpans(spanCollector.drainSpansJson(span.getRequestId()));
        // S-B7：首 token 耗时透传（null=非流式/未采集，列可空）；T-3a：快照值优先、
        // 通道兜底（消费式 take 防泄漏——双写场景下条目随之清理）
        Long channeledTtft = TtftChannel.take(span.getRequestId());
        t.setTtftMs(span.getTtftMs() != null ? span.getTtftMs() : channeledTtft);
        t.setStatus(span.getStatus());
        t.setErrorMsg(span.getErrorMsg());
        if (!queue.offer(t)) {
            dropped.incrementAndGet();
            log.warn("[AgentTrace] 缓冲队列已满，丢弃追溯: requestId={}, dropped={}",
                    t.getRequestId(), dropped.get());
        }
    }

    private void flush() {
        if (queue == null || queue.isEmpty()) {
            return;
        }
        List<AgentTrace> batch = new ArrayList<>();
        queue.drainTo(batch, Math.max(1, properties.getBatchSize()));
        for (AgentTrace t : batch) {
            traceStore.save(t);
        }
    }

    @PreDestroy
    public void destroy() {
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
        flush();
    }

    private static int safeInt(long v) {
        return v > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) v;
    }
}
