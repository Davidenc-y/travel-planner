package com.agentic.framework.trace.core;

import com.agentic.framework.trace.core.TtftChannel;
import com.agentic.framework.trace.core.TraceContext;
import com.agentic.framework.trace.config.AgenticTraceProperties;
import com.agentic.framework.async.core.AgenticExecutors;
import com.agentic.framework.trace.spi.TraceSpan;
import com.agentic.framework.trace.spi.SpanSink;
import com.agentic.framework.trace.spi.SpanToken;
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
    private final AgenticTraceProperties properties;
    /** S-B6a：Span 采集（optional 注入，缺省自给=无 bean 也不影响 trace 主流程） */
    private SpanSink spanSink = new SpanSink() {
        @Override
        public SpanToken startSpan(String requestId, String kind, String name) {
            return SpanToken.NOOP;
        }

        @Override
        public void endSpan(String requestId, SpanToken span, String status, java.util.Map<String, Object> attrs) {
        }

        @Override
        public String drainSpansJson(String requestId) {
            return null;
        }
    };

    @Autowired(required = false)
    void setSpanSink(SpanSink spanSink) {
        this.spanSink = spanSink;
    }
    // M7：实际路由模型（requestId 侧信道；end 时消费）
    private final ModelRouteTracker modelRouteTracker;

    private LinkedBlockingQueue<TraceSpan> queue;
    private ScheduledExecutorService scheduler;
    private final AtomicLong dropped = new AtomicLong();

    @PostConstruct
    public void init() {
        if (!properties.isEnabled()) {
            // BO-4：日志串 ns 化——键面=agentic.trace.enabled（travel.trace.* 旧键经桥接投影同义）
            log.info("[AgentTrace] 追溯已禁用（agentic.trace.enabled=false）");
            return;
        }
        queue = new LinkedBlockingQueue<>(Math.max(1, properties.getBufferSize()));
        // BD-audit1（P0-⑤）：经 AgenticExecutors.createScheduled 纳管（守护线程+命名+注册表指标），
        // 语义与原 newSingleThreadScheduledExecutor 等价（core=1 守护调度）
        scheduler = AgenticExecutors.createScheduled("agent-trace", 1);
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

    /** BI-7：契约面入口——消费不可变 TraceSpan；模型/Span 树/TTFT 三协作通道在采集端并入 span 后直入队（span→实体映射下沉 MysqlTraceStore 实现，BK-5b） */
    public void end(TraceSpan span) {
        if (!properties.isEnabled() || span == null) {
            return;
        }
        String model = modelRouteTracker.take(span.getRequestId());
        if (model != null && span.getModelName() == null) {
            span = span.toBuilder().modelName(model).build();
        }
        String spansJson = spanSink.drainSpansJson(span.getRequestId());
        if (spansJson != null) {
            span = span.toBuilder().spansJson(spansJson).build();
        }
        Long channeledTtft = TtftChannel.take(span.getRequestId());
        if (span.getTtftMs() == null && channeledTtft != null) {
            span = span.toBuilder().ttftMs(channeledTtft).build();
        }
        if (!queue.offer(span)) {
            dropped.incrementAndGet();
            log.warn("[AgentTrace] 缓冲队列已满，丢弃追溯: requestId={}, dropped={}",
                    span.getRequestId(), dropped.get());
        }
    }

    private void flush() {
        if (queue == null || queue.isEmpty()) {
            return;
        }
        // BW-5③：批量落库 + drain 循环至空或 3 轮（原单批 flush 在停机面丢积压批）
        int rounds = 0;
        while (rounds < 3) {
            List<TraceSpan> batch = new ArrayList<>();
            queue.drainTo(batch, Math.max(1, properties.getBatchSize()));
            if (batch.isEmpty()) {
                return;
            }
            traceStore.saveBatch(batch);
            rounds++;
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
