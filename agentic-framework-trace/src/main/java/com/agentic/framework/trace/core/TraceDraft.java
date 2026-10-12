package com.agentic.framework.trace.core;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 追溯草稿收集器（BK-5b：替代 Holder 内部的 AgentTrace 实体草稿——E-92：fw 不再触 com.travel.common 实体）。
 *
 * <p>字段与 AgentTrace 同名同 setter/getter，调用方（holder.trace.setXxx）零改动；快照边界经 Holder.snapshot() 一次成像 TraceSpan。</p>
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
    /** begin 时标记（RUNNING）；终态 status 经 snapshot 参数传递，本字段为原行为保留 */
    private String status;
}
