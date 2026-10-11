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

    @Override
    public String name() {
        return "es-milvus-reindex";
    }

    /**
     * bizId=attractionId。语义对齐 DG-3c（原消费者忽略 reindexOne 返回值）：
     * false=目标景点已不存在=毒消息防护「视为已处理」→ success=true（避免空转重投）；
     * 仅异常=success=false（消费端不 ACK 留待重投）。
     */
    @Override
    public ChannelResult apply(ChangeBatch batch) {
        try {
            boolean ok = etlService.reindexOne(Long.parseLong(batch.bizId()));
            return new ChannelResult(true, ok ? 1 : 0,
                    ok ? "reindexed" : "target-missing-treated-as-handled");
        } catch (Exception e) {
            log.warn("[ReindexEtlChannel] 重索引失败: bizId={}, err={}", batch.bizId(), e.getMessage());
            return new ChannelResult(false, 0, e.getMessage());
        }
    }
}
