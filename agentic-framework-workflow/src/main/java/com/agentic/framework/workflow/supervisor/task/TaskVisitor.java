package com.agentic.framework.workflow.supervisor.task;

import java.util.ArrayList;
import java.util.List;

/**
 * CW-A2b：组合面遍历端口（构造期校验/统计用；零 Spring 注解）。
 * CX-H8 注记：静态 {@link #leaves(TaskComponent)} 为实际使用面；实例方法 {@link #visit} 预留。
 */
@FunctionalInterface
public interface TaskVisitor {

    /** 访问一个组件（叶或组合）。 */
    void visit(TaskComponent component);

    /** 深度优先收集全部叶（前序）。 */
    static List<LeafTask> leaves(TaskComponent root) {
        List<LeafTask> out = new ArrayList<>();
        walk(root, out);
        return List.copyOf(out);
    }

    private static void walk(TaskComponent c, List<LeafTask> out) {
        if (c == null) {
            return;
        }
        if (c instanceof LeafTask leaf) {
            out.add(leaf);
            return;
        }
        for (TaskComponent child : c.children()) {
            walk(child, out);
        }
    }
}
