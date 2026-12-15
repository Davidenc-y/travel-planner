package com.agentic.framework.etl.core;

/**
 * BE-8：outbox 变更批载体（方案附录 A {@link EtlChannel#apply} 引用类型；附录未给字段定义，
 * 最小实现=业务标识+版本+载荷；幂等键=bizId+version）。
 *
 * @param taskId 任务标识——按任务记账用，null=无任务上下文（CY-B5）
 */
public record ChangeBatch(String bizId, long version, String payload, String taskId) {

    /** CY-B5：三参兼容构造（无任务上下文）。 */
    public ChangeBatch(String bizId, long version, String payload) {
        this(bizId, version, payload, null);
    }
}
