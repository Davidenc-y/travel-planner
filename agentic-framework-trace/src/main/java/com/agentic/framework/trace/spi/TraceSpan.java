package com.agentic.framework.trace.spi;

import lombok.Builder;
import lombok.Value;

import java.time.LocalDateTime;
import java.util.List;

/**
 * BI-7：链路追踪不可变数据契约（快照语义）——由 TraceContext.Holder.snapshot 工厂在
 * end 边界一次成像，AgentTraceCollector 消费本契约而非可变 Holder（方案 §3.2 spi/TraceSpan）。
 *
 * <p>方案偏差披露：现行契约=可变 Holder 全库 20+ 文件直读直写（ThreadLocal 累加器），
 * 全量迁移不可变化=20 文件级高风险改造；本单元在采集缝隙（end 边界）建立不可变快照面，
 * 累加面维持现状（快照前的观测字段写入仍走 Holder）。字段面=Collector.end 实际消费全集
 * （身份覆盖+token+路径+M8/M9/M27/S-B7 观测扩展），零预留死字段。</p>
 */
@Value
@Builder(toBuilder = true)
public class TraceSpan {

    /** 身份面（begin + 服务层/切面覆盖写入） */
    String requestId;
    LocalDateTime startTime;
    String traceType;
    String endpoint;
    String modelName;
    Long userId;
    String sessionId;
    Integer outputLength;

    /** token 累计快照 */
    long promptTokens;
    long completionTokens;
    long totalTokens;

    /** 调用路径快照（含 M9-4/M9-3/M27 观测扩展编码前的原始序） */
    List<String> path;

    /** M8-2：引用校验观测（null=未校验/未降级） */
    Double groundingRate;
    String groundingUnmatched;
    String degradedReason;

    /** M8-6：REFINE 保留性观测 */
    Double retentionRate;
    String retentionLost;

    /** M9-4/M9-3/M27 观测扩展 */
    String chatConflictViolations;
    String graphFlowWarnings;
    String focusKind;
    Boolean detourSkipped;

    /** S-B7：首 token 耗时 ms（holder 直采值；通道兜底值由采集器合成） */
    Long ttftMs;
    /** S-C2：意图名（预算档解析键） */
    String budgetIntent;
    /** CX-B5：结构化查询影子摘要（status/entity/mode/costMs；禁问句原文）。 */
    String structQueryShadow;
    /** CY-D6：通用观测属性（键控快照；空=无）。 */
    java.util.Map<String, String> attributes;

    /** 终态（end 参数快照） */
    LocalDateTime endTime;
    Long durationMs;
    String status;
    String errorMsg;
    /** S-B6a：Span 树 JSON（BK-5b 升格：采集器端并入，映射下沉实现） */
    String spansJson;
}
