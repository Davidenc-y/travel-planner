package com.agentic.framework.workflow.supervisor.task;

import com.agentic.framework.workflow.supervisor.ParallelPreExecutor;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * CI-E1：顺序组合=共享产物逐子执行（尾链/重试环的统一遍历面；子组件异常不短路沿"自然降级"；
 * 深度校验同 {@link ParallelTask} 构造期）。
 */
public final class SequentialTask implements TaskComponent {

    private final List<TaskComponent> children;
    private final int myDepth;

    public SequentialTask(List<TaskComponent> children, int myDepth) {
        if (myDepth > 2) {
            throw new IllegalStateException("CI-E1/E-155 composite depth>2");
        }
        this.children = List.copyOf(java.util.Objects.requireNonNull(children, "children"));
        this.myDepth = myDepth;
    }

    public int myDepth() {
        return myDepth;
    }

    @Override
    public ParallelPreExecutor.Outcome execute(TaskCtx ctx) {
        Map<String, Object> values = new LinkedHashMap<>();
        List<org.springframework.ai.chat.messages.AssistantMessage> messages = new java.util.ArrayList<>();
        Map<String, String> failures = new LinkedHashMap<>();
        for (TaskComponent child : children) {
            ParallelPreExecutor.Outcome part;
            try {
                part = child.execute(ctx.child());
            } catch (Exception e) {
                // 单 child 异常不短路（与 invokeParallel 现行"缺员补跑不整批失败"语义对齐）
                failures.put(child.getClass().getSimpleName(),
                        e.getClass().getSimpleName() + ": " + e.getMessage());
                continue;
            }
            values.putAll(part.values());
            messages.addAll(part.messages());
            failures.putAll(part.failures());
        }
        return new ParallelPreExecutor.Outcome(Map.copyOf(values), List.copyOf(messages), Map.copyOf(failures));
    }
}
