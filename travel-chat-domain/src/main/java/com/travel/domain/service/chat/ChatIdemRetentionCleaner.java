package com.travel.domain.service.chat;

import com.travel.domain.repository.ChatMessageIdemMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * CE-D3：幂等登记保留清理器（M4-3/P0-3 的 t_chat_message_idem 无清理任务缺口收口——
 * SessionFinalizer 时代承诺的扫描器在本类落地，R4-1 落点 chat-domain：mapper 同模块同域内聚）。
 *
 * <p>每小时一批：仅删 {@code status='COMPLETED'} 且 {@code updated_at < now-retention-days}
 * 的行（INTERRUPTED/FAILED 行保留审计面）；批删 limit 500/轮（溢出下轮续删，LIMIT 收口单轮
 * 事务规模）。7 天前幂等重放失效=声明增强面（与滚动摘要 TTL 7 天语义对齐）；回滚=
 * {@code travel.chat.idem.cleanup-enabled=false}。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChatIdemRetentionCleaner {

    private final ChatMessageIdemMapper chatMessageIdemMapper;

    /** 保留天数（默认 7=与摘要 TTL 语义对齐；初始化值=纯构造态可用） */
    @Value("${travel.chat.idem.retention-days:7}")
    private int retentionDays = 7;

    /** 清理开关（默认 true；回滚键；初始化值=纯构造态可用） */
    @Value("${travel.chat.idem.cleanup-enabled:true}")
    private boolean cleanupEnabled = true;

    /** 每小时整点后 7 分执行（错峰幂等/归档调度）。 */
    @Scheduled(cron = "0 7 * * * *")
    public int cleanExpired() {
        if (!cleanupEnabled) {
            return 0;
        }
        try {
            int removed = chatMessageIdemMapper
                    .deleteCompletedBefore(LocalDateTime.now().minusDays(retentionDays));
            if (removed > 0) {
                log.info("[IdemRetention] 清理完成: removed={}, retentionDays={}", removed, retentionDays);
            }
            return removed;
        } catch (Exception e) {
            log.warn("[IdemRetention] 清理失败（不阻断主链路）: {}", e.getMessage());
            return 0;
        }
    }
}
