package com.agentic.framework.workflow.supervisor.task;

import com.agentic.framework.workflow.supervisor.ParallelPreExecutor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.AssistantMessage;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * CI-E1 / CK-B5（甲案）：并行组合=真组合结构——持 {@code List<TaskComponent>}
 * （叶/组合同型递归；扁平 case=深度 1 树=同一路径非平行废面）。
 *
 * <p>CK-B5 语义：①构造期静态声明 myDepth + 深度帽 maxDepth（宿主经构造参数注入
 * workflowProperties.getTask().getMaxDepth()，B1 接线同族；越界=ISE 构造期拒绝）；
 * ②execute 校验 ctx.depth==myDepth（运行期失配=ISE，E-155"禁运行期静默"精神）；
 * ③子组件经 ctx.child()（depth+1 同注册表同 deadline）执行；④注册表全量注册
 * （取消穿透面），join 抛出（外层中断）→ 先 cancel(true) 全量再传播（引擎同族语义）；
 * ⑤合并：values=LinkedHashMap 按子下标序（叶级键不加前缀=扁平等价；嵌套组合键加
 * name+"."+k，name 空则原键）；messages=子序拼接；failures=同前缀规则合并。
 * 新锚 [CompositeExec]；ExecutorsHolder=本地同构（ParallelPreExecutor 私有嵌套类
 * 跨包不可达，规格预授权"本地同构获取"面）。披露：每叶 +1 虚拟线程跳（LLM 秒级
 * 调用面=延迟中性）；叶级 [ParallelPreExec] units=1 日志将出现两次（E2 单补跑
 * 语义既有形态，非新噪声）。</p>
 */
@Slf4j
public final class ParallelTask implements TaskComponent {

    private final List<TaskComponent> children;
    private final String name; // 嵌套失败键命名空间（""=不前缀=扁平等价）
    private final int myDepth; // E-155：构造期静态声明深度，与 ctx.depth 失配=ISE（单源校验）

    /** 扁平便捷构造（无命名空间；帽=committed 默认 2=E-155 现行为）。 */
    public ParallelTask(List<TaskComponent> children, int myDepth) {
        this("", children, myDepth, 2); // CO-E4：扇出帽经 4+1 参显式构造生效（缺省委托=帽 8 形态由显式构造承载）
    }

    /** CO-E4：扇出帽构造（children,myDepth,maxDepth,maxFanout——旧构造器委托默认 8=零调用点破坏；
     *  children.size()>maxFanout→构造期 ISE=并行缺口①守卫；生产扇出 2<帽 8=零行为）。 */
    public ParallelTask(List<TaskComponent> children, int myDepth, int maxDepth, int maxFanout) {
        this("", children, myDepth, maxDepth);
        if (children != null && children.size() > maxFanout) {
            throw new IllegalStateException(
                    "parallel fanout exceeded: children=" + children.size() + " > maxFanout=" + maxFanout);
        }
    }

    /** CK-B5：命名空间省略+帽显式构造（调用点面：new ParallelTask(children, myDepth, maxDepth)）。 */
    public ParallelTask(List<TaskComponent> children, int myDepth, int maxDepth) {
        this("", children, myDepth, maxDepth);
    }

    /** CK-B5：全参构造（帽经构造参数注入，调用点传 workflowProperties.getTask().getMaxDepth()）。 */
    public ParallelTask(String name, List<TaskComponent> children, int myDepth, int maxDepth) {
        if (myDepth > maxDepth) {
            // E-155：构造期拒绝（禁运行期）——组合深度守卫
            throw new IllegalStateException("CI-E1/E-155 composite depth>" + maxDepth);
        }
        this.name = name == null ? "" : name;
        this.children = List.copyOf(Objects.requireNonNull(children, "children"));
        this.myDepth = myDepth;
    }

    @Override
    public ParallelPreExecutor.Outcome execute(TaskCtx ctx) {
        if (children.isEmpty()) {
            return ParallelPreExecutor.Outcome.EMPTY;
        }
        if (ctx.depth() != myDepth) {
            throw new IllegalStateException(
                    "CK-B5 depth mismatch: ctx=" + ctx.depth() + " declared=" + myDepth);
        }
        List<CompletableFuture<ParallelPreExecutor.Outcome>> fs = children.stream()
                .map(c -> CompletableFuture.supplyAsync(() -> c.execute(ctx.child()),
                        TaskExecutorsHolder.EXECUTOR))
                .toList();
        if (ctx.registry() != null) {
            ctx.registry().addAll(fs);
        }
        try {
            CompletableFuture.allOf(fs.toArray(new CompletableFuture[0])).join();
        } catch (Exception e) {
            // 任一 join 抛出（外层中断）→ 先对全量 cancel(true) 再传播（引擎同族语义）
            for (CompletableFuture<ParallelPreExecutor.Outcome> f : fs) {
                f.cancel(true);
            }
            if (e instanceof RuntimeException re) {
                throw re;
            }
            throw new IllegalStateException("CK-B5 composite join failed", e);
        }
        Map<String, Object> values = new LinkedHashMap<>();
        List<AssistantMessage> messages = new ArrayList<>();
        Map<String, String> failures = new LinkedHashMap<>();
        int index = 0;
        for (CompletableFuture<ParallelPreExecutor.Outcome> f : fs) {
            mergeOutcome(values, messages, failures, f.join(), name, index);
            index++;
        }
        log.info("[CompositeExec] children={} produced={} messages={} failures={}",
                children.size(), values.size(), messages.size(), failures.size());
        return new ParallelPreExecutor.Outcome(Map.copyOf(values), List.copyOf(messages),
                Map.copyOf(failures));
    }

    /** CK-B5：Outcome 合并 helper（本类私有静态；扁平等价=叶级键不加前缀）。 */
    private static void mergeOutcome(Map<String, Object> values,
                                     List<AssistantMessage> messages,
                                     Map<String, String> failures,
                                     ParallelPreExecutor.Outcome outcome,
                                     String namespace, int childIndex) {
        String prefix = namespace == null || namespace.isEmpty() ? "" : namespace + ".";
        for (Map.Entry<String, Object> e : outcome.values().entrySet()) {
            values.put(prefix + e.getKey(), e.getValue());
        }
        messages.addAll(outcome.messages());
        for (Map.Entry<String, String> e : outcome.failures().entrySet()) {
            failures.put(prefix + e.getKey(), e.getValue());
        }
    }

    /** 虚拟线程执行器（本地同构=ParallelPreExecutor.ExecutorsHolder 同形态；E-87 统一注册纳管）。 */
    private static final class TaskExecutorsHolder {
        static final java.util.concurrent.ExecutorService EXECUTOR =
                com.agentic.framework.core.exec.AgenticExecutors.createVirtual("parallel-composite");
    }
}
