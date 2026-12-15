package com.agentic.framework.trace.core;

import com.agentic.framework.trace.spi.TraceSpan;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 请求级追溯上下文（F89）。
 *
 * <p>ThreadLocal 承载：当前追溯对象、requestId（与 TokenUsageInterceptor 共用）、
 * token 累计与调用路径。由 {@link TraceAspect} begin/clear，服务层与 Agent 层
 * 通过静态方法填充 user/session/endpoint/path/tokens。</p>
 */
public final class TraceContext {

    private static final ThreadLocal<Holder> HOLDER = new ThreadLocal<>();

    public static final class Holder {
        public final TraceDraft trace = new TraceDraft();
        public String requestId;
        public long promptTokens;
        public long completionTokens;
        public long totalTokens;
        public final List<String> path = new ArrayList<>();
        /** M8-2：生成端引用校验通过率（0~1；null=未校验） */
        public Double groundingRate;
        /** M8-2：未命中候选集的条目名 JSON 数组（null=未校验） */
        public String groundingUnmatched;
        /** M8-2：检索降级原因（knowledge_empty/knowledge_feign_fail；null=未降级） */
        public String degradedReason;
        /** M8-6：REFINE 保留性校验通过率（0~1；null=未校验） */
        public Double retentionRate;
        /** M8-6：静默丢失条目名 JSON 数组（null=未校验） */
        public String retentionLost;
        /** M9-4：业务路径冲突校验违规 JSON 数组（null=未观测/无输入） */
        public String chatConflictViolations;
        /** M9-3：图流节点执行次数超阈值告警 JSON 数组（null=无震荡） */
        public String graphFlowWarnings;
        /** M27（S5/E3 观测支撑）：本轮注意力焦点判定（MAINLINE/DETOUR；null=未判定） */
        public String focusKind;
        /** M27（S5/E3 观测支撑）：DETOUR 隔离是否生效（null=开关关/未命中） */
        public Boolean detourSkipped;
        /** S-B7：首 token 耗时 ms（流监听首事件打点；null=非流式/未采集） */
        public Long ttftMs;
        /** S-C2：意图名（预算档解析键；ChatRoutingStep 分类后写入，null=未分类） */
        public String budgetIntent;
        /** CY-D6：通用观测属性（键控、线程无关；写入即字符串化并截断，键只允许 [a-z0-9_.]、长度 ≤32）。 */
        public final java.util.concurrent.ConcurrentHashMap<String, String> attributes = new java.util.concurrent.ConcurrentHashMap<>();

        public void attribute(String key, String value) {
            if (key == null || !key.matches("[a-z0-9_.]{1,32}") || value == null) {
                return;
            }
            attributes.put(key, value.length() > 96 ? value.substring(0, 96) : value);
        }

        public void addPath(String node) {
            path.add(node);
        }

        /** BI-7：end 边界一次成像（不可变快照；采集器消费契约面） */
        public TraceSpan snapshot(String status, String errorMsg) {
            LocalDateTime now = LocalDateTime.now();
            return TraceSpan.builder()
                    .requestId(requestId)
                    .startTime(trace.getStartTime())
                    .traceType(trace.getTraceType())
                    .endpoint(trace.getEndpoint())
                    .modelName(trace.getModelName())
                    .userId(trace.getUserId())
                    .sessionId(trace.getSessionId())
                    .outputLength(trace.getOutputLength())
                    .promptTokens(promptTokens)
                    .completionTokens(completionTokens)
                    .totalTokens(totalTokens)
                    .path(List.copyOf(path))
                    .groundingRate(groundingRate)
                    .groundingUnmatched(groundingUnmatched)
                    .degradedReason(degradedReason)
                    .retentionRate(retentionRate)
                    .retentionLost(retentionLost)
                    .chatConflictViolations(chatConflictViolations)
                    .graphFlowWarnings(graphFlowWarnings)
                    .focusKind(focusKind)
                    .detourSkipped(detourSkipped)
                    .ttftMs(ttftMs)
                    .budgetIntent(budgetIntent)
                    .structQueryShadow(trace.getStructQueryShadow())   // CX-B5：影子摘要随 snapshot 落库
                    // CY-D6：通用观测属性快照（空=不落，快照隔离用不可变拷贝；
                    // 属性通道落 Holder——02 片段的 trace.attributes 引用按落位语义改为 Holder 直引）
                    .attributes(attributes == null || attributes.isEmpty()
                            ? null : java.util.Map.copyOf(attributes))
                    .endTime(now)
                    .durationMs(trace.getStartTime() == null ? null
                            : java.time.Duration.between(trace.getStartTime(), now).toMillis())
                    .status(status)
                    .errorMsg(errorMsg)
                    .build();
        }
    }

    private TraceContext() {
    }

    public static boolean active() {
        return HOLDER.get() != null;
    }

    public static Holder current() {
        return HOLDER.get();
    }

    public static Holder begin(String requestId) {
        Holder h = new Holder();
        h.requestId = requestId;
        h.trace.setRequestId(requestId);
        h.trace.setStartTime(java.time.LocalDateTime.now());
        h.trace.setStatus("RUNNING");
        HOLDER.set(h);
        return h;
    }

    public static void clear() {
        HOLDER.remove();
    }

    /** CO-E6：异步段上下文搬运（Runnable 形态）——捕获当前 Holder→子线程 set→finally 恢复/清理；
     *  ThreadLocal 语义维持=纯线程局部搬运不新建 Holder（键控并发律合规：无共享可变态，
     *  子线程只读消费场景）。captured=null（无 trace 上下文）=任务原样执行零行为。 */
    public static Runnable propagate(Runnable task) {
        Holder captured = HOLDER.get();
        if (captured == null) {
            return task;
        }
        return () -> {
            HOLDER.set(captured);
            try {
                task.run();
            } finally {
                HOLDER.remove();
            }
        };
    }

    /** CO-E6：异步段上下文搬运（Supplier 形态——supplyAsync 带返回值调用点）。 */
    public static <T> java.util.function.Supplier<T> propagate(java.util.function.Supplier<T> task) {
        Holder captured = HOLDER.get();
        if (captured == null) {
            return task;
        }
        return () -> {
            HOLDER.set(captured);
            try {
                return task.get();
            } finally {
                HOLDER.remove();
            }
        };
    }
}
