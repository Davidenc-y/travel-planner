package com.agentic.framework.memory.core;

/** BE-10b：记忆槽位 SPI——框架管读写/合并/失效机制，业务只声明 schema。 */
public interface MemorySlot {
    String slotName();                              // profile.preference / corpus.city / ...

    SlotSchema schema();                            // 字段名/类型/容量上限

    String read(long userId);

    void write(long userId, String payload);        // payload=schema 约束的 JSON
}
