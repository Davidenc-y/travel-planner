package com.travel.knowledge.etl;

import com.travel.knowledge.etl.EtlOutbox;
import com.travel.knowledge.repository.EtlOutboxMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * DG-3b/3c：ETL 变更事件 outbox 写入服务。
 *
 * <p>三更新点中的 Import（upsert/insert 路径与 importOne）与 Enrich（回写成功处）在数据落库旁
 * 调用 {@link #writeEvent}；writeEvent 经 Mapper 加入调用方事务（同事务写 outbox），落库成功后
 * 同步 XADD {@link #streamKey()} 通知消费端（DG-3c 消费组重索引）。</p>
 *
 * <p>语义（方案 §五 DG-3 2026-09-13 修订版）：outbox 行为兜底一致性通道的<b>权威记录</b>；
 * XADD 失败仅 WARN 不回滚不阻断（DG-4 --repair 与 PD-1 断言兜底）。第三点"人工补录"无应用层
 * 代码站点，其一致性由 DG-4 对账 --repair 覆盖。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EtlOutboxService {

    private final EtlOutboxMapper outboxMapper;
    private final StringRedisTemplate redisTemplate;
    private final org.springframework.core.env.Environment environment;

    /** BL-3c（R3）：ns 派生 stream 键（ns=travel 等价锚值）；BW-3 起唯一键源（消费端委托本方法，E-114）。 */
    public String streamKey() {
        return com.agentic.framework.cache.core.RedisKeyRegistry.resolveNamespace(environment) + ":etl:changes";
    }

    /** 写入一条变更事件：同事务落 outbox 行，成功后同步 XADD 通知（失败不阻断） */
    public void writeEvent(Long attractionId, String changeType) {
        writeEvent(attractionId, changeType, null);
    }

    /** CV-B3（op3）：带任务标识重载（任务进度面关联；taskId=null=无任务路径） */
    public void writeEvent(Long attractionId, String changeType, String taskId) {
        EtlOutbox event = new EtlOutbox();
        event.setAttractionId(attractionId);
        event.setChangeType(changeType);
        event.setTaskId(taskId);
        outboxMapper.insert(event);
        // CV-F7b（op2）：XADD 改 afterCommit（提交前不 XADD——无活动事务时立即发）
        if (org.springframework.transaction.support.TransactionSynchronizationManager
                .isSynchronizationActive()) {
            final Long aid = attractionId;
            final String ct = changeType;
            final String tid = taskId;
            org.springframework.transaction.support.TransactionSynchronizationManager
                    .registerSynchronization(
                            new org.springframework.transaction.support.TransactionSynchronization() {
                                @Override
                                public void afterCommit() {
                                    publishToStream(aid, ct, tid);
                                }
                            });
        } else {
            publishToStream(attractionId, changeType, taskId);
        }
        log.info("[EtlOutbox] 事件写入: attractionId={}, changeType={}, taskId={}",
                attractionId, changeType, taskId);
    }

    /** CV-B1（op2）：重索引成功收口（status=CONSUMED；recordFailure 异常不阻断主链路）。 */
    public void recordSuccess(Long attractionId) {
        recordSuccess(attractionId, null);
    }

    /** CY-B5：按任务收口（taskId=null=旧的按景点批量语义，其它调用方零改动）。 */
    public void recordSuccess(Long attractionId, String taskId) {
        try {
            outboxMapper.recordSuccess(attractionId, taskId);
        } catch (Exception e) {
            log.warn("[EtlOutbox] recordSuccess 失败（不阻断）: attractionId={}, err={}",
                    attractionId, e.getMessage());
        }
    }

    /**
     * CV-B1（op2）：重索引失败累计——retry_count+1+error 覆写；累计 ≥
     * {@code travel.etl.outbox.max-retry}（默认 5）→ 置 DEAD 停止空转重投（留人工回放）。
     */
    public boolean recordFailure(Long attractionId, String error) {
        return recordFailure(attractionId, error, null);
    }

    /** CY-B5：按任务失败累计（taskId=null=旧批量语义；超限判断只看本次范围内的 PENDING 行）。 */
    public boolean recordFailure(Long attractionId, String error, String taskId) {
        try {
            String trimmed = error == null ? "" : error.substring(0, Math.min(500, error.length()));
            outboxMapper.recordFailure(attractionId, trimmed, taskId);
            int maxRetry = etlOutboxMaxRetry();
            var wrapper = new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<EtlOutbox>()
                    .eq(EtlOutbox::getAttractionId, attractionId)
                    .eq(EtlOutbox::getStatus, "PENDING");
            if (taskId != null) {
                wrapper.eq(EtlOutbox::getTaskId, taskId);
            }
            var rows = outboxMapper.selectList(wrapper);
            boolean overLimit = rows.stream().anyMatch(r -> r.getRetryCount() != null
                    && r.getRetryCount() >= maxRetry);
            if (overLimit) {
                outboxMapper.markDead(attractionId, trimmed, taskId);
                log.error("[EtlOutbox] 失败累计超限置 DEAD（停止空转重投，留人工回放）: "
                        + "attractionId={}, taskId={}, maxRetry={}", attractionId, taskId, maxRetry);
                return true;
            }
            return false;
        } catch (Exception e) {
            log.warn("[EtlOutbox] recordFailure 失败（不阻断主链路）: attractionId={}, err={}",
                    attractionId, e.getMessage());
            return false;
        }
    }

    /** CV-B1：EtlProperties 可选注入（R5 判例：@Autowired setter=可选件缺省安全；单元直构缺省 5）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.travel.knowledge.config.EtlProperties etlProps;

    @org.springframework.beans.factory.annotation.Autowired
    public void setEtlProps(com.travel.knowledge.config.EtlProperties etlProps) {
        this.etlProps = etlProps;
    }

    /** CV-B1（op2）：max-retry 读取（E-168 绑定面=EtlProperties；E-189 绑定断言见测试）。 */
    public int etlOutboxMaxRetry() {
        return etlProps != null ? etlProps.getOutbox().getMaxRetry() : 5;
    }

    /** DG-3c：XADD 通知（field 含 attractionId/changeType；重复消费幂等由消费端按 attractionId upsert 承担）。
     * CE-D1（R2-5）：改 MapRecord+XAddOptions.maxlen(10_000).approximateTrimming(true)——逐字照
     * RedisStreamEventBus.java 先例形态（防无界积压，与 writeback 主流对齐；XLEN 现值 2823≪10k 零回收影响）。 */
    private void publishToStream(Long attractionId, String changeType) {
        publishToStream(attractionId, changeType, null);
    }

    /** CY-B5：三参 XADD（taskId 可空，空串占位=旧消费端忽略未知字段）。 */
    private void publishToStream(Long attractionId, String changeType, String taskId) {
        try {
            java.util.LinkedHashMap<String, Object> fields = new java.util.LinkedHashMap<>();
            fields.put("attractionId", String.valueOf(attractionId));
            fields.put("changeType", changeType == null ? "" : changeType);
            fields.put("taskId", taskId == null ? "" : taskId);
            redisTemplate.opsForStream().add(
                    org.springframework.data.redis.connection.stream.StreamRecords.newRecord()
                            .in(streamKey()).ofMap(fields),
                    org.springframework.data.redis.connection.RedisStreamCommands.XAddOptions
                            .maxlen(10_000L).approximateTrimming(true));
        } catch (Exception e) {
            log.warn("[EtlOutbox] XADD 失败（outbox 行已落库，不回滚不阻断）: attractionId={}, err={}",
                    attractionId, e.getMessage());
        }
    }

    /** CY-B5：补投（供 EtlOutboxRepublisher 调用；内部即三参 XADD）。 */
    public void republish(Long attractionId, String changeType, String taskId) {
        publishToStream(attractionId, changeType, taskId);
    }
}
