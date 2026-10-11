package com.agentic.framework.etl.core;

/** BE-8：ETL 目标通道 SPI——outbox 变更批的应用端。 */
public interface EtlChannel {
    String name();                                  // es / milvus / 自定义

    ChannelResult apply(ChangeBatch batch);         // 幂等：按 bizId+version 跳过已应用

    default int order() { return 0; }               // 通道间次序（先索引后缓存失效等）
}
