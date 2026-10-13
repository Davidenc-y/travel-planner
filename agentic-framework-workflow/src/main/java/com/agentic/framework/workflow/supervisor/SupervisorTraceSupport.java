package com.agentic.framework.workflow.supervisor;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.agentic.framework.trace.core.TraceContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * M6-58/T9 Step4：Supervisor 追溯上下文写入工具（从 TravelSupervisorAgent 迁出）。
 *
 * <p>F89 调用路径与 token 累计语义逐字节等价，被阻塞/图流执行器共用。
 * BM-3（R17/R5）：改注入 {@link SupervisorResponseRenderer} 中性接口——框架缺省 no-op
 * （FrameworkWorkflowAutoConfiguration @ConditionalOnMissingBean），宿主运行时由
 * chat-domain 业务实现常驻（chat 输出路径等价留闸门 A 实弹）；纯单测供 stub。</p>
 */
@Component
public class SupervisorTraceSupport {

    private static final Logger log = LoggerFactory.getLogger(SupervisorTraceSupport.class);

    private final SupervisorResponseRenderer renderer;

    public SupervisorTraceSupport(SupervisorResponseRenderer renderer) {
        this.renderer = renderer;
    }

    /** F89：token 累计写入追溯上下文 */
    public void applyTraceTokens(long[] usage) {
        if (!TraceContext.active()) {
            return;
        }
        TraceContext.Holder h = TraceContext.current();
        h.promptTokens += usage[0];
        h.completionTokens += usage[1];
        h.totalTokens += usage[2];
    }

    /** S-B7：首 token 耗时写入追溯上下文（null 安全村；非流式不写）。
     *  T-3a：跳过路径 DEBUG 诊断（thread/active/ttft——执行线程与 begin 线程不一致时
     *  active=false 此前静默跳过无日志可证；DEBUG 保留，供审计相起服相定位） */
    public void applyTraceTtft(Long ttftMs) {
        if (ttftMs == null) {
            return;
        }
        if (!TraceContext.active()) {
            log.debug("[AgentTrace][ttft-diag] holder 不可用跳过（线程不一致预期）: thread={}, active=false, ttftMs={}",
                    Thread.currentThread().getName(), ttftMs);
            return;
        }
        TraceContext.current().ttftMs = ttftMs;
    }

    /** F89：调用路径 [supervisor, preference_analysis, ...] 写入追溯上下文。
     *  BN-2（G-BN2）：段键映射经 {@link SupervisorResponseRenderer#segmentKeys()} 下沉业务侧
     *  （缺省空 map=退化仅 supervisor 段；宿主运行时业务实现承载同映射=ns=travel 下逐字节等价）。 */
    public void applyTracePath(OverAllState state) {
        if (!TraceContext.active()) {
            return;
        }
        TraceContext.Holder h = TraceContext.current();
        h.addPath("supervisor");
        for (java.util.Map.Entry<String, String> e : renderer.segmentKeys().entrySet()) {
            if (!renderer.toText(state.value(e.getKey())).isBlank()) {
                h.addPath(e.getValue());
            }
        }
    }
}
