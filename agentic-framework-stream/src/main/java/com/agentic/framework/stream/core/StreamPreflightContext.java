package com.agentic.framework.stream.core;

/**
 * BP-1：流式门禁产物顶层标记——{@link StreamPreflight#context()} 自 Object 收窄的定界类型。
 *
 * <p>形态裁决（语言约束核扩展判例，R2 的 permits 维度）：原方案定 sealed interface
 * permits 三实现，但本代码库全仓无 module-info（unnamed module 编译模式），sealed
 * permits 受同包约束（unnamed module 下 permitted 子类型必须与 sealed 声明同包）——
 * 三实现分处 {@code service.executor} 包、travel-knowledge 包、travel-common 包，
 * 跨包不可编译；travel-common 仅依赖 agentic-framework-core（DTO 无法 implements，
 * 新增模块依赖边越界）。故定为非 sealed 标记接口：强转消除走 instanceof pattern
 * matching（编译期类型恢复、无强转字节码），sealed 红利（无 default 穷尽编译断言）
 * 在本形态下不可兑现，如实披露入 BP 审计日志。</p>
 */
public interface StreamPreflightContext {
}
