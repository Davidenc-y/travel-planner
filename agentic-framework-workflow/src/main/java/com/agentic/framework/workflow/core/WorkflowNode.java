package com.agentic.framework.workflow.core;

import com.alibaba.cloud.ai.graph.agent.ReactAgent;

/**
 * BF-7b：工作流节点 SPI（BE-9b 留缺补建，E-67；参照 Spring Batch Tasklet 步骤模式——
 * 具名+可执行+注册即编排）。
 *
 * <p>签名适配基准=四个 ReAct 业务子代理的既有公共面（name+getAgent）：
 * 编排层经 Spring 原生 List 注入收集全部实现（E-69），按 {@link #name()} 索引调度。</p>
 *
 * @author david_ency
 * @since BF-7b
 */
public interface WorkflowNode {

    /** 节点名（编排注册键/观测埋点，如 attraction_filter/preference_analysis/route_arrangement/budget_estimation）。 */
    String name();

    /** 节点承载的可执行 ReAct 代理（编排层取用面）。 */
    ReactAgent agent();
}
