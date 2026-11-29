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

    private final EtlTaskMapper taskMapper;

    @Override
    public EtlTask create(String taskType, int total, Long operatorId) {
        EtlTask task = new EtlTask();
        task.setTaskId(UUID.randomUUID().toString());
        task.setTaskType(taskType);
        task.setStatus(EtlTask.STATUS_PENDING);
        task.setTotal(total);
        task.setDone(0);
        task.setFailed(0);
        task.setOperatorId(operatorId);
        task.setCreatedAt(LocalDateTime.now());
        task.setUpdatedAt(LocalDateTime.now());
        taskMapper.insert(task);
        return task;
    }

    @Override
    public void start(String taskId) {
        EtlTask task = require(taskId);
        task.setStatus(EtlTask.STATUS_RUNNING);
        task.setUpdatedAt(LocalDateTime.now());
        taskMapper.updateById(task);
    }

    @Override
    public void recordSuccess(String taskId) {
        EtlTask task = require(taskId);
        task.setDone(safe(task.getDone()) + 1);
        if (settled(task)) {
            task.setStatus(EtlTask.STATUS_SUCCESS);
        }
        task.setUpdatedAt(LocalDateTime.now());
        taskMapper.updateById(task);
    }

    @Override
    public void recordFailure(String taskId, String error) {
        EtlTask task = require(taskId);
        task.setFailed(safe(task.getFailed()) + 1);
        if (settled(task)) {
            // 到位判定：failed>0 → PARTIAL；done==0 → FAILED
            task.setStatus(safe(task.getDone()) > 0
                    ? EtlTask.STATUS_PARTIAL : EtlTask.STATUS_FAILED);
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
