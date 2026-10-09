package com.agentic.framework.trace;

import com.agentic.framework.async.TravelExecutors;
import com.travel.common.entity.AgentTrace;
import com.travel.common.trace.SpanCollector;
import com.travel.common.trace.TraceStore;
import org.springframework.beans.factory.annotation.Autowired;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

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
@Component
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

    /** 结束一次调用：填充结束时间/耗时/token/路径/状态并入队 */
    public void end(TraceContext.Holder holder, String status, String errorMsg) {
        if (!properties.isEnabled() || holder == null) {
            return;
        }
        AgentTrace t = holder.trace;
        LocalDateTime now = LocalDateTime.now();
        t.setEndTime(now);
        t.setDurationMs(java.time.Duration.between(t.getStartTime(), now).toMillis());
        t.setTokenTotal(safeInt(holder.totalTokens));
        t.setTokenPrompt(safeInt(holder.promptTokens));
        t.setTokenCompletion(safeInt(holder.completionTokens));
        t.setCallPath(holder.path.isEmpty() ? null
                : com.travel.common.util.JsonUtils.toJson(holder.path));
        // M9-4/M9-3：观测扩展字段编码进 callPath JSON（不新增 DB 列，后端日志/DB 可查）
        if (holder.chatConflictViolations != null) {
            holder.path.add("chatConflictViolations=" + holder.chatConflictViolations);
        }
        if (holder.graphFlowWarnings != null) {
            holder.path.add("graphFlowWarnings=" + holder.graphFlowWarnings);
        }
        // M27（S5/E3 观测支撑）：焦点判定与隔离生效编码进 callPath（观测期达标量化数据源）
        if (holder.focusKind != null) {
            holder.path.add("focus=" + holder.focusKind);
        }
        if (Boolean.TRUE.equals(holder.detourSkipped)) {
            holder.path.add("detourSkip=true");
        }
        if (!holder.path.isEmpty()) {
            t.setCallPath(com.travel.common.util.JsonUtils.toJson(holder.path));
        }
        // M8-2：引用校验与降级观测字段（null 不覆盖）
        if (holder.groundingRate != null) {
            t.setGroundingRate(holder.groundingRate);
        }
        if (holder.groundingUnmatched != null) {
            t.setGroundingUnmatched(holder.groundingUnmatched);
        }
        // M8-6：REFINE 保留性观测字段（null 不覆盖）
        if (holder.retentionRate != null) {
            t.setRetentionRate(holder.retentionRate);
        }
        if (holder.retentionLost != null) {
            t.setRetentionLost(holder.retentionLost);
        }
        String model = modelRouteTracker.take(holder.requestId);
        if (model != null) {
            t.setModelName(model);
        }
        // S-B6a：Span 树透传（B-4 采集器 drain 取走即清理；无 spans 时 null 不写）
        t.setSpans(spanCollector.drainSpansJson(holder.requestId));
        // S-B7：首 token 耗时透传（null=非流式/未采集，列可空）；T-3a：holder 优先、
        // 通道兜底（消费式 take 防泄漏——双写场景下条目随之清理）
        Long channeledTtft = TtftChannel.take(holder.requestId);
        t.setTtftMs(holder.ttftMs != null ? holder.ttftMs : channeledTtft);
        t.setStatus(status);
        t.setErrorMsg(errorMsg);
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
