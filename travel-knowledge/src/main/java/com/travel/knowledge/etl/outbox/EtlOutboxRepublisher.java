package com.travel.knowledge.etl.outbox;

import com.agentic.framework.lock.annotation.LockStrategy;
import com.travel.knowledge.entity.EtlTask;
import com.travel.knowledge.etl.EtlOutbox;
import com.travel.knowledge.etl.EtlOutboxService;
import com.travel.knowledge.etl.EtlTaskReaper;
import com.travel.knowledge.repository.EtlOutboxMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * CY-B5b：outbox 补投任务——PENDING 且 2 分钟前落库的行重新 XADD（消费端崩溃/Redis 抖动
 * 时的兜底通道；行幂等由消费端按 attractionId upsert 承担）。
 * 写法照 {@link com.travel.knowledge.etl.EtlTaskReaper}（@Scheduled + @AgenticLock SKIP_AFTER_RETRY）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EtlOutboxRepublisher {

    private final EtlOutboxMapper outboxMapper;
    private final EtlOutboxService outboxService;

    @Scheduled(fixedDelayString = "${travel.etl.outbox.republish-interval-ms:60000}")
    // CY-B5b：多实例锁（同 EtlTaskReaper 判例；补投幂等安全，锁只省重复扫描）
    @com.agentic.framework.lock.annotation.AgenticLock(
            name = "'etl:outbox:republish'", strategy = LockStrategy.SKIP_AFTER_RETRY,
            waitSeconds = 0)
    public int republish() {
        try {
            List<EtlOutbox> stale = outboxMapper.selectList(
                    new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<EtlOutbox>()
                            .eq(EtlOutbox::getStatus, "PENDING")
                            .lt(EtlOutbox::getCreatedAt, java.time.LocalDateTime.now().minusMinutes(2))
                            .orderByAsc(EtlOutbox::getId)
                            .last("LIMIT 200"));
            int n = 0;
            for (EtlOutbox row : stale) {
                outboxService.republish(row.getAttractionId(), row.getChangeType(), row.getTaskId());
                n++;
            }
            if (n > 0) {
                log.info("[EtlOutboxRepublisher] 补投完成: count={}", n);
            }
            return n;
        } catch (Exception e) {
            log.warn("[EtlOutboxRepublisher] 补投失败（下轮重试）: err={}", e.getMessage());
            return 0;
        }
    }
}
