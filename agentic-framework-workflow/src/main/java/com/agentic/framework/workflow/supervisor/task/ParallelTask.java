package com.agentic.framework.workflow.supervisor.task;

import com.agentic.framework.workflow.config.AgenticWorkflowProperties;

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
 * 跨包不可达，规格预授权"本地同构获取"面）。披露：每叶 +2 线程跳（组合层提交 +
 * 前执行层提交；LLM 秒级调用面=延迟中性）；叶级 [ParallelPreExec] units=1 日志将出现两次（E2 单补跑
 * 语义既有形态，非新噪声）。</p>
 *
 * <p>CY-E5 op7：嵌套命名空间（name≠空）当前没有宿主消费者，生产恒用空前缀（扁平形态）；
 * 命名空间面保留为框架能力，构造期键查重按运行期合并口径的全限定键进行（见构造器）。</p>
 */
@Slf4j
public final class ParallelTask implements TaskComponent {

    private final List<TaskComponent> children;
    private final String name; // 嵌套失败键命名空间（""=不前缀=扁平等价）
    private final int myDepth; // E-155：构造期静态声明深度，与 ctx.depth 失配=ISE（单源校验）

    /** 扁平便捷构造（无命名空间；CV-A8b（op1）：帽/深度改读配置缺省，不再硬编码）。 */
    public ParallelTask(List<TaskComponent> children, int myDepth) {
        this("", children, myDepth, AgenticWorkflowProperties.Task.defaultMaxDepth(),
                AgenticWorkflowProperties.Task.defaultMaxFanout());
    }

    /** CO-E4：扇出帽构造（children,myDepth,maxDepth,maxFanout——旧构造器委托默认 8=零调用点破坏；
     *  children.size()>maxFanout→构造期 ISE=并行缺口①守卫；生产扇出 2<帽 8=零行为）。
     *  CV-A8b（op1）：扇出帽校验收敛至全参私有校验器=全部构造生效。 */
    public ParallelTask(List<TaskComponent> children, int myDepth, int maxDepth, int maxFanout) {
        this("", children, myDepth, maxDepth, maxFanout);
    }

    /** CK-B5：命名空间省略+帽显式构造（调用点面：new ParallelTask(children, myDepth, maxDepth)）。
     *  CV-A8b（op1）：扇出帽=配置缺省（原可绕过面闭合）。 */
    public ParallelTask(List<TaskComponent> children, int myDepth, int maxDepth) {
        this("", children, myDepth, maxDepth, AgenticWorkflowProperties.Task.defaultMaxFanout());
    }

    /** CK-B5：全参构造（帽经构造参数注入，调用点传 workflowProperties.getTask().getMaxDepth()）。
     *  CV-A8b（op1）：扇出帽在全部构造生效；CW-A5：委托 6 参构造（总叶数帽=配置缺省）。 */
    public ParallelTask(String name, List<TaskComponent> children, int myDepth, int maxDepth,
                        int maxFanout) {
        this(name, children, myDepth, maxDepth, maxFanout,
                AgenticWorkflowProperties.Task.defaultMaxTotalLeaves());
    }

    /** CW-A5：6 参唯一校验通道（深度帽 + 扇出帽 + 重复 outputKey + 总叶数帽）。 */
    public ParallelTask(String name, List<TaskComponent> children, int myDepth, int maxDepth,
                        int maxFanout, int maxTotalLeaves) {
        if (myDepth > maxDepth) {
            // E-155：构造期拒绝（禁运行期）——组合深度守卫
            throw new IllegalStateException("CI-E1/E-155 composite depth>" + maxDepth);
        }
        if (children != null && children.size() > maxFanout) {
            throw new IllegalStateException(
                    "parallel fanout exceeded: children=" + children.size() + " > maxFanout=" + maxFanout);
        }
        this.name = name == null ? "" : name;
        this.children = List.copyOf(Objects.requireNonNull(children, "children"));
        this.myDepth = myDepth;
        // CW-A2b：构造期重复 outputKey 校验（原在合并期才抛=已花 tokens 才失败）。
        // CY-E5 op7：按“对外产出键”的全限定形态查重，与 mergeOutcome 的运行期判定同口径——
        // 嵌套组合下的叶键带各级命名空间前缀：不同命名空间里的同名叶不是冲突，
        // 而“叶键 a.b 与兄弟组合 a 内的叶 b”这类运行期才相撞的形态在构造期就拦下。
        collectOutcomeKeys(this, "", new java.util.HashSet<String>());
        List<LeafTask> allLeaves = TaskVisitor.leaves(this);
        if (maxTotalLeaves > 0 && allLeaves.size() > maxTotalLeaves) {
            throw new IllegalStateException(
                    "composite leaves exceeded: " + allLeaves.size() + " > maxTotalLeaves=" + maxTotalLeaves);
        }
    }

    /** CK-B5：name 版四参构造（CV-A8b（op1）：扇出帽=配置缺省——原绕过面闭合，校验仍单点）。 */
    public ParallelTask(String name, List<TaskComponent> children, int myDepth, int maxDepth) {
        this(name, children, myDepth, maxDepth, AgenticWorkflowProperties.Task.defaultMaxFanout());
    }

    /**
     * CY-E5 op7：递归收集组合对外产出的全限定键，同层重复即构造期冲突。前缀规则与 {@link #mergeOutcome}
     * 一致：组合自身有名=给子项键加 {@code name.}（其中无名子项——叶或无名组合——再按子下标区分）；
     * 组合自身无名=前缀透传（是否加下标由上一层决定）。
     */
    private static void collectOutcomeKeys(ParallelTask composite, String prefix, java.util.Set<String> keys) {
        String base = composite.name.isEmpty() ? prefix : prefix + composite.name + ".";
        boolean nested = !composite.name.isEmpty();
        int index = 0;
        for (TaskComponent child : composite.children()) {
            boolean unnamedChild = child.name() == null || child.name().isEmpty();
            String childPrefix = nested && unnamedChild ? base + index + "." : base;
            if (child instanceof LeafTask leaf) {
                String key = childPrefix + leaf.unit().outputKey();
                if (!keys.add(key)) {
                    throw new IllegalStateException("output_key_conflict: " + key);
                }
            } else if (child instanceof ParallelTask childComposite) {
                collectOutcomeKeys(childComposite, childPrefix, keys);
            }
            // 其余 TaskComponent 实现（如测试里的 lambda 单元）产出键不可静态得知——留给运行期合并判定
            index++;
        }
    }

    /** CV-A8b（op2）：本组合命名空间读取面（嵌套子项键生成/冲突判定用）。 */
    @Override
    public String name() {
        return name;
    }

    @Override
    public List<TaskComponent> children() {
        return children;
    }

    @Override
    public ParallelPreExecutor.Outcome execute(TaskCtx ctx) {
        if (children.isEmpty()) {
            return ParallelPreExecutor.Outcome.EMPTY;
        }
        // CY-E5 op7：提交子任务前先看取消标记——组合在提交前已被取消就不再往下派发
        if (ctx.isCancelled()) {
            throw new com.agentic.framework.stream.cancellation.TurnInterruptedException("composite cancelled");
        }
        if (ctx.depth() != myDepth) {
            throw new IllegalStateException(
                    "CK-B5 depth mismatch: ctx=" + ctx.depth() + " declared=" + myDepth);
        }
        // CV-A8b（op3）：单元线程中断面由 ParallelPreExecutor 提交面注册（真单元线程所在）；
        // 本 worker 仅编排（join 阻塞非可中断点），视图不再重复注册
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
            Throwable root = com.agentic.framework.workflow.supervisor.ReactiveBlockSupport.findRootCause(e);
            if (root instanceof java.util.concurrent.CancellationException) {
                // CW-A4：取消信号归一（宿主统一按中断处理，不落 vendor 回退）
                throw new com.agentic.framework.stream.cancellation.TurnInterruptedException("composite cancelled");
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
            String childName = children.get(index).name();
            mergeOutcome(values, messages, failures, f.join(), name, index, childName);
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
                                     String namespace, int childIndex, String childName) {
        boolean nested = namespace != null && !namespace.isEmpty();
        // CV-A8b（op2）：嵌套面下无名子组合按子下标生成键命名空间（防同名互覆）；
        // 有名子组合沿用 namespace 面（其内部已按自身 name 前缀）；扁平面（无命名空间）逐字等价
        String prefix = nested
                ? (childName == null || childName.isEmpty()
                        ? namespace + "." + childIndex + "."
                        : namespace + ".")
                : "";
        for (Map.Entry<String, Object> e : outcome.values().entrySet()) {
            String key = prefix + e.getKey();
            Object prev = values.put(key, e.getValue());
            if (prev != null) {
                // CV-A8b（op2）：同名键冲突显式抛出（原静默覆盖=并行缺口）
                throw new IllegalStateException("output_key_conflict: " + key);
            }
        }
        messages.addAll(outcome.messages());
        for (Map.Entry<String, String> e : outcome.failures().entrySet()) {
            String key = prefix + e.getKey();
            if (failures.put(key, e.getValue()) != null) {
                throw new IllegalStateException("output_key_conflict: " + key);
            }
        }
    }

    /** 虚拟线程执行器（本地同构=ParallelPreExecutor.ExecutorsHolder 同形态；E-87 统一注册纳管）。 */
    private static final class TaskExecutorsHolder {
        static final java.util.concurrent.ExecutorService EXECUTOR =
                com.agentic.framework.core.exec.AgenticExecutors.createVirtual("parallel-composite");
    }
}
