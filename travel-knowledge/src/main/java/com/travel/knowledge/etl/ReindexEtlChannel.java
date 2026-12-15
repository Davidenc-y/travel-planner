package com.travel.knowledge.etl;

import com.agentic.framework.etl.core.ChangeBatch;
import com.agentic.framework.etl.core.ChannelResult;
import com.agentic.framework.etl.core.EtlChannel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * BF-7a：ES/Milvus 重索引通道（EtlChannel SPI 首个生产实现，E-67）。
 *
 * <p>方案 §3.2「ES/Milvus 索引同步类 implements」的实测形态：索引双写内化于
 * {@link AttractionEtlService#reindexOne}（单方法幂等 upsert 双库）——拆分为两独立通道
 * 会重复 embed/双写（行为风险），故以单通道内化双存储语义（名 es-milvus-reindex），
 * 幂等键=bizId+version 由 reindexOne 的 upsert 语义天然承担（E-33 现状等价）。</p>
 *
 * @author david_ency
 * @since BF-7a
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReindexEtlChannel implements EtlChannel {

    private final AttractionEtlService etlService;

    /** CV-B1（op2）：outbox 面（R5 判例可选 setter 注入；缺省 null=跳过记录面=旧形态安全）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private EtlOutboxService outboxService;

    @org.springframework.beans.factory.annotation.Autowired
    public void setOutboxService(EtlOutboxService outboxService) {
        this.outboxService = outboxService;
    }

    @Override
    public String name() {
        return "es-milvus-reindex";
    }

    /**
     * bizId=attractionId。语义对齐 DG-3c（原消费者忽略 reindexOne 返回值）：
     * false=目标景点已不存在=毒消息防护「视为已处理」→ success=true（避免空转重投）；
     * 仅异常=success=false（消费端不 ACK 留待重投）。
     */
    /**
     * CV-B1：三态映射——REINDEXED→(true,1)；TARGET_MISSING→(true,0) 幂等 ACK；
     * FAILED→(false,0) 不 ACK 留 PEL 重投（outbox 记失败/超限转 DEAD=op2，随下拍落地）。
     */
    @Override
    public ChannelResult apply(ChangeBatch batch) {
        Long attractionId = Long.parseLong(batch.bizId());
        try {
            ReindexOutcome outcome = etlService.reindexOne(attractionId);
            return switch (outcome) {
                case REINDEXED -> {
                    if (outboxService != null) {
                        outboxService.recordSuccess(attractionId, batch.taskId());
                    }
                    yield new ChannelResult(true, 1, "reindexed");
                }
                case TARGET_MISSING -> new ChannelResult(true, 0, "target-missing");
                case FAILED -> {
                    boolean dead = outboxService != null
                            && outboxService.recordFailure(attractionId, "reindex failed", batch.taskId());
                    if (dead) {
                        // 超限已置 DEAD：停止空转重投（对消费端=已处理，留人工回放）；
                        // CY-B5：终态失败——记失败但 ACK，不再空转重投
                        yield new ChannelResult(true, 0, "dead-after-retries", true);
                    }
                    yield new ChannelResult(false, 0, "reindex-failed");
                }
            };
        } catch (Exception e) {
            log.warn("[ReindexEtlChannel] 重索引失败: bizId={}, err={}", batch.bizId(), e.getMessage());
            return new ChannelResult(false, 0, e.getMessage());
        }
    }
}
