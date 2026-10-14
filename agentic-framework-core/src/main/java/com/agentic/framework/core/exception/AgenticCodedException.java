package com.agentic.framework.core.exception;

/**
 * BR-1（R1 接口形态）：框架编码异常契约——业务异常实现框架接口（方向=业务→框架 ✓），
 * 替代框架对 travel-common 的反向依赖（E-106 反向边终清的接口前提）。
 *
 * <p>消费面=ChatStreamServiceImpl preflight 与 doStream error 分派：
 * {@code e instanceof AgenticCodedException} 分流提取 code/message（提取面等价，
 * 零行为变化——现有唯一实现=travel-common BusinessException）。
 * Lock 族模式第三例：LockFailureException（类继承形态，BP-6）→ 本接口（实现形态），
 * 更适合 catch 面（业务异常基类继承树零改动）。</p>
 *
 * <p>语法形态实锚：纯接口【不可】直接作 catch 参数（catch 参数须 Throwable 子型），
 * 亦【不可】{@code extends Throwable}（接口只能继承接口，JLS 9.1.2）——故消费面
 * 统一为 instanceof 分流（编译双实锚修正，行为逐点等价）。本接口刻意不携带
 * message 契约（message 经 Throwable 分支变量取用）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public interface AgenticCodedException {

    /** 业务码（与 BusinessException#getCode 契约等价）。 */
    int getCode();
}
