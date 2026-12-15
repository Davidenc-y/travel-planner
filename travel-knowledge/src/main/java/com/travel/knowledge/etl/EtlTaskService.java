package com.travel.knowledge.etl;

import com.travel.knowledge.entity.EtlTask;

/**
 * CV-B3：ETL/重索引任务进度面（状态机 PENDING→RUNNING→SUCCESS/PARTIAL/FAILED；
 * 到位判定 done+failed>=total；failed>0 → PARTIAL，done==0 → FAILED）。
 */
public interface EtlTaskService {

    /** 创建任务行（status=PENDING；taskType=SINGLE/BATCH/SCAN）。 */
    EtlTask create(String taskType, int total, Long operatorId);

    /** CW-D2a：带目标创建（targetType/targetId；任务中心联查用）。 */
    EtlTask create(String taskType, int total, Long operatorId, String targetType, Long targetId);

    /** CW-D2a：任务中心分页（status/type/operator/attraction/时间窗过滤）。 */
    com.travel.knowledge.dto.TaskPage page(com.travel.knowledge.dto.TaskQuery q);

    /** 置 RUNNING。 */
    void start(String taskId);

    /** CY-B5b：PENDING→RUNNING（stage=reindex）；已终态/不存在=零更新（幂等）。 */
    void markRunningIfPending(String taskId);

    /** done+1；全部到位 → SUCCESS（failed==0 前提下）。 */
    void recordSuccess(String taskId);

    /** failed+1；到位后 failed>0 → PARTIAL，done==0 → FAILED。error 截 500 字符。 */
    void recordFailure(String taskId, String error);

    /** 读取任务行（不存在返回 null）。 */
    EtlTask get(String taskId);
}
