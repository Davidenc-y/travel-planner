package com.agentic.framework.workflow.cancellation;

/**
 * 取消订阅观测 SPI（BK-6c/R14：解绑 turn-cancellation 对 travel-common EventConsumerRegistry
 * 的直接依赖——fw 定义观测契约，业务侧桥接 bean 委托 EventConsumerRegistry 保观测面；
 * 缺省 no-op 由 FrameworkWorkflowAutoConfiguration 供给）。
 */
public interface CancellationListenerObserver {

    /** 生命周期注册（组/名/开关键/start/stop——EventConsumerRegistry.register 同形） */
    void register(String group, String name, String enabledKey, Runnable start, Runnable stop);

    /** 消费观测 */
    void recordConsumed(String consumerKey);

    /** 拒绝观测 */
    void recordRejected(String consumerKey);
}
