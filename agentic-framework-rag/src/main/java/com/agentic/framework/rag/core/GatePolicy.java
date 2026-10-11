package com.agentic.framework.rag.core;

/**
 * BE-7：门控裁决 SPI——方案附录 A 注释行"judge(ctx)->GateVerdict(PASS/ABSTAIN/LOW_CONFIDENCE/DEGRADE, reason)"
 * 的最小契约化（ctx 类型附录未定义，最小实现=GateContext 载体）。
 */
public interface GatePolicy {

    /**
     * BG-6（E-72）：SPI 语义唯一标识——缺省=实现类简名（RerankGate 等）。
     * 消费端 Spring Map 注入（key=beanName）后须按本方法 re-key 为业务索引，
     * 禁直接用 beanName 做业务键；实现方声明稳定业务名应显式覆写。
     */
    default String name() { return getClass().getSimpleName(); }

    /** 对检索产物做通过/弃答/低信/降级裁决。 */
    GateVerdict judge(GateContext ctx);
}
