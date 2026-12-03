package com.agentic.framework.workflow.config;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 框架工作流配置属性（BG-4a，前缀 {@code agentic.workflow.*}——E-71 全覆盖铁律）。
 *
 * <p>BU-12②：trace 三镜像键（trace-enabled/store/buffer-size）已删——真面=agentic.trace.*
 * （AgenticTraceProperties 单源）；本类不再镜像业务/他模块键域。
 * （历史声明面曾镜像 {@code 迁移期旧键族} 键域缺省，BO-2b：legacy TraceProperties 已删，
 * 不删——红线⑬ 精神）。cancellation 通道旋钮留旧类（跨实例广播为部署面配置，暂不纳入
 * 框架声明面）。既有部署旧键经 NamespaceBridge 重写投影继续生效（BG-5 兼容层双读已废止=CT-A4 单读终态）（§六披露）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Validated
@ConfigurationProperties(prefix = "agentic.workflow")
public class AgenticWorkflowProperties {

    /** 框架工作流装配总开关（缺省 true=现状开；复合注解 @ConditionalOnAgenticWorkflow 同源消费）。 */
    private boolean enabled = true;



    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }




    /** CI-E3：图外组合面三新语义键（默认关=现行为逐字节；字节等价接线律 R3）。 */
    private final Task task = new Task();

    public Task getTask() {
        return task;
    }

    /** CI-E3：task 嵌套段（cancel-on-interrupt 默认 false / unit-deadline-ms 默认 0=关）。 */
    public static class Task {
        /** CV-A8b（op1）：非显式构造的缺省帽读取源（配置缺省=committed 形态；实例绑定不回写静态面）。 */
        private static final AgenticWorkflowProperties DEFAULTS = new AgenticWorkflowProperties();

        /** CV-A8b（op1）：ParallelTask 二参构造等缺省深度（=配置缺省 2，不再硬编码）。 */
        public static int defaultMaxDepth() {
            return DEFAULTS.getTask().getMaxDepth();
        }

        /** CV-A8b（op1）：ParallelTask 缺省扇出帽（=配置缺省 8）。 */
        public static int defaultMaxFanout() {
            return DEFAULTS.getTask().getMaxFanout();
        }

        /** CW-A5：ParallelTask 缺省总叶数帽（=配置缺省 16）。 */
        public static int defaultMaxTotalLeaves() {
            return DEFAULTS.getTask().getMaxTotalLeaves();
        }

        /** true=TurnCancellation 检查点检出中断后对组合面注册的单元 future 全量 cancel(true)。 */
        private boolean cancelOnInterrupt = false;
        /** 0=关；&gt;0=组合面单元 deadline（ms，取 min(键值, 墙钟余量) 语义由消费方落实）。 */
        private long unitDeadlineMs = 0;

        /** CK-B5：组合深度帽（agentic.workflow.task.max-depth，committed 默认 2=现 E-155 行为）。
         *  CV-A8b：@Min(1) 构造/绑定守卫（0/负=组合面退化非法）。 */
        @Min(1)
        private int maxDepth = 2;

        /** CO-E4：扇出帽（agentic.workflow.task.max-fanout，缺省 8——生产扇出 2<帽=零行为；
         *  宿主构造点显式传参时生效）。 */
        private int maxFanout = 8;

        /** CW-A5：组合树总叶数帽（0=不限；默认 16）。 */
        @Min(0)
        private int maxTotalLeaves = 16;

        /** CW-A5：全树共享并发预算（0=不限=扁平旧行为）。 */
        @Min(0)
        private int maxConcurrency = 0;

        public int getMaxTotalLeaves() {
            return maxTotalLeaves;
        }

        public void setMaxTotalLeaves(int maxTotalLeaves) {
            this.maxTotalLeaves = maxTotalLeaves;
        }

        public int getMaxConcurrency() {
            return maxConcurrency;
        }

        public void setMaxConcurrency(int maxConcurrency) {
            this.maxConcurrency = maxConcurrency;
        }

        public int getMaxFanout() {
            return maxFanout;
        }

        public void setMaxFanout(int maxFanout) {
            this.maxFanout = maxFanout;
        }

        public int getMaxDepth() {
            return maxDepth;
        }

        public void setMaxDepth(int maxDepth) {
            this.maxDepth = maxDepth;
        }

        public boolean isCancelOnInterrupt() {
            return cancelOnInterrupt;
        }

        public void setCancelOnInterrupt(boolean cancelOnInterrupt) {
            this.cancelOnInterrupt = cancelOnInterrupt;
        }

        public long getUnitDeadlineMs() {
            return unitDeadlineMs;
        }

        public void setUnitDeadlineMs(long unitDeadlineMs) {
            this.unitDeadlineMs = unitDeadlineMs;
        }
    }

    /** BU-13①：子代理规范序（泛化 List——{@code agentic.workflow.subagent-order}，宿主
     * 显式配置业务名；缺省空=回落消费方静态规范序[M20-2 基线]）。 */
    private final java.util.List<String> subagentOrder = new java.util.ArrayList<>();

    public java.util.List<String> getSubagentOrder() {
        return subagentOrder;
    }
}
