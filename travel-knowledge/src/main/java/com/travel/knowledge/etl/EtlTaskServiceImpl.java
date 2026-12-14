package com.travel.knowledge.etl;

import com.travel.knowledge.entity.EtlTask;
import com.travel.knowledge.repository.EtlTaskMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * CV-B3：任务进度状态机实现（管理端低频操作=select-then-update 语义足够；
 * 到位判定 done+failed>=total；error 截 500 字符）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EtlTaskServiceImpl implements EtlTaskService {

    /** error 列宽（VARCHAR(500)） */
    private static final int ERROR_MAX = 500;

    /** CY 实弹 L8（2026-12-15）：task_type 列宽（VARCHAR(16)，建表注释 SINGLE/BATCH/SCAN）。 */
    public static final int TASK_TYPE_MAX_LEN = 16;

    private final EtlTaskMapper taskMapper;

    @Override
    public EtlTask create(String taskType, int total, Long operatorId) {
        return create(taskType, total, operatorId, null, null);
    }

    @Override
    public EtlTask create(String taskType, int total, Long operatorId, String targetType, Long targetId) {
        // CY 实弹 L8：超宽类型名原先要到插入时才报“数据过长”（HTTP 500 且难定位）——前置校验给出明确原因
        if (taskType == null || taskType.isBlank()) {
            throw new com.travel.common.exception.BusinessException(
                    com.travel.common.exception.ErrorCode.PARAM_INVALID, "task_type 不能为空");
        }
        if (taskType.length() > TASK_TYPE_MAX_LEN) {
            throw new com.travel.common.exception.BusinessException(
                    com.travel.common.exception.ErrorCode.PARAM_INVALID,
                    "task_type 超过列宽 " + TASK_TYPE_MAX_LEN + " 字符: " + taskType);
        }
        EtlTask task = new EtlTask();
        task.setTaskId(UUID.randomUUID().toString());
        task.setTaskType(taskType);
        task.setStatus(EtlTask.STATUS_PENDING);
        task.setTotal(total);
        task.setDone(0);
        task.setFailed(0);
        task.setOperatorId(operatorId);
        // CW-D2a：任务中心目标面
        task.setTargetType(targetType);
        task.setTargetId(targetId);
        task.setCreatedAt(LocalDateTime.now());
        task.setUpdatedAt(LocalDateTime.now());
        taskMapper.insert(task);
        return task;
    }

    @Override
    public com.travel.knowledge.dto.TaskPage page(com.travel.knowledge.dto.TaskQuery q) {
        long current = Math.max(1, q.getPage());
        com.baomidou.mybatisplus.extension.plugins.pagination.Page<java.util.Map<String, Object>> p =
                new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(current, q.getSize());
        com.baomidou.mybatisplus.core.metadata.IPage<java.util.Map<String, Object>> result =
                taskMapper.selectTaskPage(p, q);
        return new com.travel.knowledge.dto.TaskPage(
                result.getTotal(), current, q.getSize(), result.getRecords());
    }

    @Override
    public void start(String taskId) {
        EtlTask task = require(taskId);
        task.setStatus(EtlTask.STATUS_RUNNING);
        task.setUpdatedAt(LocalDateTime.now());
        taskMapper.updateById(task);
    }

    /** CY-B5b：PENDING→RUNNING（stage=reindex）；已终态/不存在=零更新（幂等）。 */
    @Override
    public void markRunningIfPending(String taskId) {
        taskMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<EtlTask>()
                .eq(EtlTask::getTaskId, taskId)
                .eq(EtlTask::getStatus, EtlTask.STATUS_PENDING)
                .set(EtlTask::getStatus, EtlTask.STATUS_RUNNING)
                .set(EtlTask::getStage, "reindex")
                .set(EtlTask::getUpdatedAt, LocalDateTime.now()));
    }

    @Override
    public void recordSuccess(String taskId) {
        EtlTask task = require(taskId);
        task.setDone(safe(task.getDone()) + 1);
        if (settled(task)) {
            // CW-F2（#144）：曾有失败时到位终态为 PARTIAL（原无条件 SUCCESS 覆盖失败记录）
            task.setStatus(safe(task.getFailed()) > 0
                    ? EtlTask.STATUS_PARTIAL : EtlTask.STATUS_SUCCESS);
            // CW-D3：到位写终态时间
            task.setFinishedAt(LocalDateTime.now());
        }
        task.setUpdatedAt(LocalDateTime.now());
        taskMapper.updateById(task);
    }

    @Override
    public void recordFailure(String taskId, String error) {
        EtlTask task = require(taskId);
        task.setFailed(safe(task.getFailed()) + 1);
        // CW-D3：稳定机器码 + 用户文案（技术细节留在 error 原文）
        com.travel.common.enums.TaskErrorCode tec =
                com.travel.common.enums.TaskErrorCode.classify(error);
        task.setErrorCode(tec.code());
        task.setUserMessage(tec.getUserMessage());
        if (settled(task)) {
            // 到位判定：failed>0 → PARTIAL；done==0 → FAILED
            task.setStatus(safe(task.getDone()) > 0
                    ? EtlTask.STATUS_PARTIAL : EtlTask.STATUS_FAILED);
            task.setFinishedAt(LocalDateTime.now());
        }
        task.setError(truncate(error));
        task.setUpdatedAt(LocalDateTime.now());
        taskMapper.updateById(task);
    }

    @Override
    public EtlTask get(String taskId) {
        return taskMapper.selectById(taskId);
    }

    private boolean settled(EtlTask task) {
        return safe(task.getDone()) + safe(task.getFailed()) >= safe(task.getTotal());
    }

    private static int safe(Integer v) {
        return v == null ? 0 : v;
    }

    private static String truncate(String error) {
        if (error == null) {
            return null;
        }
        return error.length() <= ERROR_MAX ? error : error.substring(0, ERROR_MAX);
    }

    private EtlTask require(String taskId) {
        EtlTask task = taskMapper.selectById(taskId);
        if (task == null) {
            throw new IllegalArgumentException("etl task not found: " + taskId);
        }
        return task;
    }
}
