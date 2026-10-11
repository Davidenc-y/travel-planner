package com.agentic.framework.memory.core;

import java.util.Map;

/**
 * BE-10b：槽位模式描述（方案附录 A 引用类型；附录未给字段定义，
 * 最小实现=字段名→类型映射+容量上限；E-62 冻结约束接口签名）。
 */
public record SlotSchema(Map<String, String> fields, int maxEntries) {
}
