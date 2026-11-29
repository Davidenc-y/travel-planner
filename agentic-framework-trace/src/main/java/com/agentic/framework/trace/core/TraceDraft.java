package com.agentic.framework.trace.core;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 追溯草稿收集器（BK-5b：替代 Holder 内部的实体草稿——E-92：fw 不再触宿主业务实体）。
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

    /** CV-C9a：structquery shadow 观测列（status=…;entity=…;mode=…;costMs=… 摘要串——
     *  禁问句原文与谓词值原文，E-170/CV-C9 op3 同律）。 */
    private String structQueryShadow;

    /** CV-C9b：structquery 路由提示（聚合事实面=DIRECT——ChatRoutingStep 读到即改判直答）。 */
    private String structQueryRouteHint;
}