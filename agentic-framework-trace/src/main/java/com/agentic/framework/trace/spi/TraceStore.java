package com.agentic.framework.trace.spi;


/**
 * Agent 追溯存储端口（F89）。
 *
 * <p>抽象落库实现：MySQL（默认）/ 日志降级。当前宿主业务侧提供两实现
 * （{@code MysqlTraceStore}/{@code LogTraceStore}，经 {@code travel.trace.store} 条件装配；
 * 宿主 RAG 链路的独立开关与本端口无涉），
 * travel-trace 模块拆分为远期预留（届时只迁移本接口与实现）。</p>
 */
public interface TraceStore {

    /** 保存一条追溯记录（实现方保证不抛异常，失败降级日志） */
    void save(TraceSpan span);

    /** BW-5③：批量保存（默认逐条委托 save；MySQL 实现覆写为单批 INSERT——停机丢批面收敛）。 */
    default void saveBatch(java.util.List<TraceSpan> spans) {
        for (TraceSpan span : spans) {
            save(span);
        }
    }
}
