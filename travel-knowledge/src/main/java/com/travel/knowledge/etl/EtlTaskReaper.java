package com.travel.knowledge.etl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.travel.knowledge.entity.EtlTask;
import com.travel.knowledge.repository.EtlOutboxMapper;
import com.travel.knowledge.repository.EtlTaskMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * CW-F9b（#117）：卡死 ETL 任务回收器（默认开，每 60s 扫一轮）。
 * 扫描 PENDING/RUNNING 且 updated_at 超过阈值的任务，按其 outbox 终态三分支收敛：
 * ①全终态→按 done/failed 回填到位规则；②仍有 PENDING→FAILED(pendingOutbox=K)；③无 outbox 行→FAILED(no outbox)。
 * 更新条件带 status IN (PENDING,RUNNING)（多实例幂等免锁）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EtlTaskReaper {

    private final EtlTaskMapper taskMapper;
    private final EtlOutboxMapper outboxMapper;

    /** 回收总开关（默认 true=修复态；false=完全关闭）。 */
    @Value("${travel.etl.task-reaper.enabled:true}")
    private boolean reaperEnabled = true;

    /** 陈旧阈值（分钟，默认 30）。 */
    @Value("${travel.etl.task-reaper.stale-minutes:30}")
    private int staleMinutes = 30;

    @Scheduled(fixedDelay = 60_000)
    // CX-F2 op3：多实例回收锁（同上判例；回面幂等本就安全，锁只省重复扫描）
    @com.agentic.framework.lock.annotation.AgenticLock(
            name = "'etl:task-reaper'", strategy = com.agentic.framework.lock.annotation.LockStrategy.SKIP_AFTER_RETRY,
            waitSeconds = 0)
    public void reap() {
        if (!reaperEnabled) {
            return;
        }
        LocalDateTime threshold = LocalDateTime.now().minusMinutes(Math.max(1, staleMinutes));
        List<EtlTask> stale = taskMapper.selectList(new LambdaQueryWrapper<EtlTask>()
                .in(EtlTask::getStatus, EtlTask.STATUS_PENDING, EtlTask.STATUS_RUNNING)
                .lt(EtlTask::getUpdatedAt, threshold));
        if (stale.isEmpty()) {
            return;
        }
        for (EtlTask task : stale) {
            settleOne(task);
        }
    }

    /** 单任务三分支收敛（更新条件带 status IN (PENDING,RUNNING)=多实例幂等）。 */
    void settleOne(EtlTask task) {
        long pending = outboxMapper.selectCount(new LambdaQueryWrapper<EtlOutbox>()
                .eq(EtlOutbox::getTaskId, task.getTaskId())
                .eq(EtlOutbox::getStatus, "PENDING"));
        if (pending > 0) {
            finish(task, EtlTask.STATUS_FAILED, 0, safe(task.getTotal()),
                    "timeout: pendingOutbox=" + pending);
            return;
        }
        // 全终态或无行：按行数回填
        long totalRows = outboxMapper.selectCount(new LambdaQueryWrapper<EtlOutbox>()
                .eq(EtlOutbox::getTaskId, task.getTaskId()));
        if (totalRows == 0) {
            finish(task, EtlTask.STATUS_FAILED, 0, safe(task.getTotal()), "timeout: no outbox");
            return;
        }
        int done = Math.toIntExact(outboxMapper.selectCount(new LambdaQueryWrapper<EtlOutbox>()
                .eq(EtlOutbox::getTaskId, task.getTaskId())
                .eq(EtlOutbox::getStatus, "CONSUMED")));
        int failed = Math.toIntExact(outboxMapper.selectCount(new LambdaQueryWrapper<EtlOutbox>()
                .eq(EtlOutbox::getTaskId, task.getTaskId())
                .eq(EtlOutbox::getStatus, "DEAD")));
        String status = failed > 0
                ? (done > 0 ? EtlTask.STATUS_PARTIAL : EtlTask.STATUS_FAILED)
                : EtlTask.STATUS_SUCCESS;
        finish(task, status, done, failed, null);
    }

    private void finish(EtlTask task, String status, int done, int failed, String error) {
        LambdaUpdateWrapper<EtlTask> uw = new LambdaUpdateWrapper<EtlTask>()
                .eq(EtlTask::getTaskId, task.getTaskId())
                .in(EtlTask::getStatus, EtlTask.STATUS_PENDING, EtlTask.STATUS_RUNNING)
                .set(EtlTask::getStatus, status)
                .set(EtlTask::getDone, done)
                .set(EtlTask::getFailed, failed)
                .set(EtlTask::getError, error)
                .set(EtlTask::getUpdatedAt, LocalDateTime.now());
        int updated = taskMapper.update(null, uw);
        if (updated > 0) {
            log.info("[EtlTaskReaper] 陈旧任务回收: taskId={}, status={}, done={}, failed={}, error={}",
                    task.getTaskId(), status, done, failed, error);
        }
    }

    private static int safe(Integer v) {
        return v == null ? 0 : v;
    }
}
