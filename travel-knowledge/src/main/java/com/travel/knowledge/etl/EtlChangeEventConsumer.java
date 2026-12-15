package com.travel.knowledge.etl;

import com.agentic.framework.etl.core.ChangeBatch;
import com.agentic.framework.etl.core.ChannelResult;
import com.agentic.framework.etl.core.EtlChannel;
import com.travel.knowledge.repository.EtlOutboxMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * DG-3c：ETL 变更事件消费者（Redis Stream 消费组模式，E-15 裁定通道）。
 *
 * <p>消费组 {@link #GROUP} 消费 {@link EtlOutboxService#streamKey()}：每条事件按 attractionId 调
 * {@link AttractionEtlService#reindexOne}（幂等 upsert ES/Milvus）；处理成功后<b>先标记
 * outbox consumed=1（DG-3c-fix，PD-1 断言①）再 XACK</b>；异常不 ACK 留待重投
 * （方案 §五 DG-3c 语义）。目标景点已不存在视为已处理并 ACK（避免毒消息空转）。</p>
 *
 * <p>CC-2a（E-137 消费端三件套）：实例化消费者名（hostname-PID）+XINFO GROUPS 两步建组
 * 验证+XCLAIM 空闲回收——与 WritebackEventConsumer（CA-4c 已验证模式）同构，ETL 侧统一收口；
 * 本消费者无 gray 门（R2-1 三差异确认面：fixedDelay 值/无 gray/通道管线处理）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@Component
public class EtlChangeEventConsumer {

    /** 消费组名 */
    public static final String GROUP = "etl-reindex-group";
    /** CC-2a③：空闲回收阈值（idle>60s 领回重处理；CA-4c 同值） */
    static final long RECLAIM_IDLE_MS = 60_000L;
    /** CC-2a③：单轮回收批量上限 */
    static final int RECLAIM_BATCH = 50;

    /** CC-2a①/E-137：消费者名实例化（hostname-PID 后缀；静态共名 knowledge-1 退役——
     * 多实例同名消费面收口；消费者名累积=组观测噪音非泄漏，PEL 回收唯一依赖空闲回收，
     * 禁 DELCONSUMER=R5-2 判例）。 */
    static String buildConsumerName() {
        String host;
        try {
            host = java.net.InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            host = "unknown-host";
        }
        return "knowledge-" + host + "-" + ProcessHandle.current().pid();
    }

    /** 本实例消费者名（每 JVM 一次性求值；实例名唯一单测直连点） */
    public static final String CONSUMER_NAME = buildConsumerName();

    private final StringRedisTemplate redisTemplate;
    /** BF-7a 后主链路经 channels 通道化；本字段保留=通道内部件的直接观察面与既有构造锚 */
    private final AttractionEtlService etlService;
    /** DG-3c-fix：消费成功后回写 outbox consumed 标记 */
    private final EtlOutboxMapper outboxMapper;
    /** BW-3（E-114）：stream 键唯一源=生产端 streamKey()（键值 ns=travel 时逐字节同值，派生逻辑单源） */
    private final EtlOutboxService outboxService;

    /** CV-B3（op3 尾）：任务进度面（recordSuccess/recordFailure；测试直构传 mock）。 */
    private final EtlTaskService etlTaskService;
    /** CW-F2（#144）：重投记账去重开关（true=修复态，false=旧行为回退）。 */
    @org.springframework.beans.factory.annotation.Value("${travel.etl.task-outcome-dedupe-enabled:true}")
    private boolean taskOutcomeDedupeEnabled = true;
    /** BG-7（E-72 两步法）：Spring 原生 Map 注入全部 EtlChannel（key=beanName）——通道收集点位 */
    private final Map<String, EtlChannel> channelsByBeanName;
    /** BG-7（E-72 两步法）：按 EtlChannel.name()（es-milvus-reindex/cache-invalidate）re-key 的业务索引——beanName 不再做业务键 */
    private final Map<String, EtlChannel> channelsByName;
    /** CC-3a：消费循环骨架（框架编排面：read/ACK/两步建组/XCLAIM 回收收敛；键/组/消费者名/
     * 回收参数经 Spec 传入，单条业务语义经 handler 留本类） */
    private final com.agentic.framework.etl.core.StreamConsumerSkeleton skeleton;

    /**
     * BG-7（E-72 两步法）：显式构造器承接 re-key——Spring Map 注入（key=beanName）后按
     * EtlChannel.name() 重建业务索引（重复通道名 warn 保留先到）。构造器收口等价于
     * 方案 @PostConstruct 形态（直构单测路径 @PostConstruct 不触发，r9 同披露）。
     * 应用次序仍按 order() 排序（process 内），name() 仅作索引键不改变执行次序语义。
     * BW-3：Environment 参数撤除（键派生单源化，改注入生产端 EtlOutboxService）。
     * CC-3a：消费循环编排委托框架骨架（AutoConfig @Bean 注入）。
     */
    public EtlChangeEventConsumer(StringRedisTemplate redisTemplate,
                                  AttractionEtlService etlService,
                                  EtlOutboxMapper outboxMapper,
                                  Map<String, EtlChannel> channelsByBeanName,
                                  EtlOutboxService outboxService,
                                  EtlTaskService etlTaskService,
                                  com.agentic.framework.etl.core.StreamConsumerSkeleton skeleton) {
        this.redisTemplate = redisTemplate;
        this.etlService = etlService;
        this.outboxMapper = outboxMapper;
        this.outboxService = outboxService;
        this.etlTaskService = etlTaskService;
        this.channelsByBeanName = channelsByBeanName == null ? Map.of() : channelsByBeanName;
        this.skeleton = skeleton;
        Map<String, EtlChannel> byName = new LinkedHashMap<>();
        this.channelsByBeanName.forEach((beanName, channel) -> {
            if (byName.putIfAbsent(channel.name(), channel) != null) {
                log.warn("[EtlChangeEventConsumer] 通道名 '{}' (bean={}) 重复注册，保留先到实现", channel.name(), beanName);
            }
        });
        this.channelsByName = byName;
    }

    /** CC-3a：消费规格（键=生产端单源 streamKey() 逐轮解析；组/消费者名/回收参数=CC-2a 常量面）。 */
    private com.agentic.framework.etl.core.StreamConsumerSkeleton.Spec spec() {
        return new com.agentic.framework.etl.core.StreamConsumerSkeleton.Spec(
                outboxService.streamKey(), GROUP, CONSUMER_NAME, RECLAIM_IDLE_MS, RECLAIM_BATCH);
    }

    /**
     * 消费一轮（生产由 @Scheduled 轮询；单测直接调用）。
     *
     * <p>CC-3a：轮询/建组/读取/ACK 编排委托框架骨架，单条业务语义（通道管线+outbox 标记）
     * 经 {@link #process} 注入。</p>
     *
     * @return 本轮成功处理（已 ACK）条数
     */
    @Scheduled(fixedDelay = 5000)
    public long consumeOnce() {
        return skeleton.consumeOnce(spec(), this::process);
    }

    /**
     * 单条处理（BF-7a 通道化）：ChangeBatch → 按 order 依次过 EtlChannel 通道 →
     * 标记 outbox consumed=1（DG-3c-fix）；返回 true 后由骨架 ACK（CC-3a）。
     * 任一通道 success=false 返回 false 不 ACK 留待重投
     * （缓存通道自愈 fail-open 恒 success=true，见 CacheInvalidateEtlChannel 契约）。
     */
    private boolean process(MapRecord<String, Object, Object> record) {
        String attractionId = String.valueOf(record.getValue().get("attractionId"));
        Object changeType = record.getValue().get("changeType");
        // CV 审计修复（实弹抓出）：任务 id 必须在通道执行**之前**读取——生产链路的 ReindexEtlChannel
        // 成功即经 EtlOutboxService.recordSuccess 把该 outbox 行置 CONSUMED；原实现在通道之后才按
        // status='PENDING' 查行=恒空 → 任务进度永不落账（管理端进度卡恒 PENDING/0%）。
        // 二次修复（实弹：同一景点 1.5s 内连发 8 次编辑只记了 1 个任务）：recordSuccess 是按 attractionId
        // 的**批量**收口（该景点全部未终态行一次置 CONSUMED），而一次重索引覆盖这些行的全部修改——
        // 故须快照该景点**全部**待处理任务 id 并逐一记账，否则其余任务永久 PENDING（进度卡无限轮询）。
        // CY-B5：流消息带 taskId 就只认它（升级前旧消息无该字段=仍按旧逻辑快照全部待处理任务）
        Object taskIdRaw = record.getValue().get("taskId");
        String taskId = taskIdRaw == null || String.valueOf(taskIdRaw).isBlank() ? null : String.valueOf(taskIdRaw);
        List<String> taskIdsForOutcome = taskId == null ? pendingTaskIds(attractionId) : List.of(taskId);
        try {
            // E-33 等价载体：version 现网流无此字段（-1 占位）；payload=changeType
            ChangeBatch batch = new ChangeBatch(attractionId, -1L,
                    changeType == null ? "" : String.valueOf(changeType), taskId);
            List<EtlChannel> ordered = channelsByName.values().stream()
                    .sorted(Comparator.comparingInt(EtlChannel::order))
                    .toList();
            // CV-B3（op3 尾）：任务进度挂钩（失败/成功均计；无任务行=零动作；task id=通道前快照）
            // CY-B5b：通道循环前标记 RUNNING（PENDING→RUNNING；异常吞并 WARN 不阻断消费）。
            // 审计修复：原先这段实际放在通道循环之后、记账之前——注释写“循环前”，运行态却从未可见；
            // 挪到循环之前使其名副其实（处理中被看板看到的是 RUNNING）。
            for (String tid : taskIdsForOutcome) {
                try {
                    etlTaskService.markRunningIfPending(tid);
                } catch (Exception runningFailure) {
                    log.warn("[EtlChangeEventConsumer] markRunning 失败（不阻断）: taskId={}, err={}",
                            tid, runningFailure.getMessage());
                }
            }
            // CY-B5：非终态失败=不 ACK；终态失败=记失败但 ACK（不再空转重投）
            String failureMsg = null;
            boolean terminal = false;
            for (EtlChannel channel : ordered) {
                ChannelResult result = channel.apply(batch);
                if (!result.success() || result.terminalFailure()) {
                    failureMsg = channel.name() + ": " + result.message();
                    if (!result.success()) {
                        log.warn("[EtlChangeEventConsumer] 通道 {} 应用失败不 ACK（留待重投）: record={}, attractionId={}, msg={}",
                                channel.name(), record.getId(), attractionId, result.message());
                        break;
                    }
                    // CY-B5：终态失败（如重试超限置 DEAD）——记任务失败、ACK，不再空转重投
                    terminal = true;
                    log.error("[EtlChangeEventConsumer] 通道 {} 终态失败（已 ACK）: record={}, attractionId={}, taskId={}, msg={}",
                            channel.name(), record.getId(), attractionId, taskId, result.message());
                    break;
                }
            }
            recordTaskOutcomes(taskIdsForOutcome, attractionId, failureMsg == null, failureMsg);
            if (failureMsg != null && !terminal) {
                return false;
            }
            // DG-3c-fix：ACK 前标记 outbox consumed=1（PD-1 断言①；markConsumed 异常同走不 ACK 重投）
            outboxMapper.markConsumed(Long.parseLong(attractionId));
            log.info("[EtlChangeEventConsumer] 事件已消费并重索引: record={}, attractionId={}, channels={}",
                    record.getId(), attractionId, ordered.stream().map(EtlChannel::name).toList());
            return true;
        } catch (Exception e) {
            log.warn("[EtlChangeEventConsumer] 消费失败不 ACK（留待重投）: record={}, attractionId={}, err={}",
                    record.getId(), attractionId, e.getMessage());
            recordTaskOutcomes(taskIdsForOutcome, attractionId, false, String.valueOf(e.getMessage()));
            return false;
        }
    }

    /** CV-B3（op3 尾）：按 bizId+PENDING 取该景点**全部** outbox 行的 task_id（去重、按行序；ChangeBatch
     *  不携带 taskId=预检登记；行缺 task_id 的剔除；无行=空表=零动作）。须在通道执行前调用；
     *  查询异常吞并 WARN 返回空表（不阻断消费主链）。 */
    private List<String> pendingTaskIds(String attractionId) {
        try {
            return outboxMapper.selectList(
                    new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.travel.knowledge.etl.EtlOutbox>()
                            .eq(com.travel.knowledge.etl.EtlOutbox::getAttractionId, Long.parseLong(attractionId))
                            .eq(com.travel.knowledge.etl.EtlOutbox::getStatus, "PENDING")
                            .orderByAsc(com.travel.knowledge.etl.EtlOutbox::getId))
                    .stream()
                    .map(com.travel.knowledge.etl.EtlOutbox::getTaskId)
                    .filter(java.util.Objects::nonNull)
                    .distinct()
                    .toList();
        } catch (Exception e) {
            log.warn("[EtlChangeEventConsumer] 任务行读取失败（不阻断）: attractionId={}, err={}", attractionId, e.getMessage());
            return List.of();
        }
    }

    /** CV-B3（op3 尾）：任务进度记账（task id=通道前快照，逐个）；异常吞并 WARN（不阻断消费主链）。 */
    private void recordTaskOutcomes(List<String> taskIds, String attractionId, boolean success, String message) {
        for (String taskId : taskIds) {
            recordTaskOutcome(taskId, attractionId, success, message);
        }
    }

    /** CW-F2：任务记账幂等键（{ns}:etl:task:settled:{taskId}:{attractionId}）。 */
    String settledDedupeKey(String taskId, String attractionId) {
        return settledDedupeKey(taskId, attractionId, true);
    }

    /** CY-B5b：按结果分族——成功键不变（与存量兼容），失败键 +":fail"（先失败后成功=各记一次）。 */
    String settledDedupeKey(String taskId, String attractionId, boolean success) {
        String ns = "app";
        if (outboxService != null) {
            String sk = outboxService.streamKey();
            if (sk != null && sk.indexOf(':') > 0) {
                ns = sk.substring(0, sk.indexOf(':'));
            }
        }
        return ns + ":etl:task:settled:" + taskId + ":" + attractionId + (success ? "" : ":fail");
    }

    /** CV-B3（op3 尾）/ CW-F2（#144）：单任务进度记账（含 Redis SETNX 去重，fail-open）；异常吞并 WARN（不阻断消费主链）。 */
    void recordTaskOutcome(String taskId, String attractionId, boolean success, String message) {
        if (taskId == null) {
            return;
        }
        if (taskOutcomeDedupeEnabled && redisTemplate != null
                && attractionId != null && !attractionId.isBlank()) {
            try {
                var ops = redisTemplate.opsForValue();
                if (ops != null) {
                    Boolean first = ops.setIfAbsent(
                            settledDedupeKey(taskId, attractionId, success), "1", java.time.Duration.ofDays(1));
                    if (Boolean.FALSE.equals(first)) {
                        log.debug("[EtlChangeEventConsumer] 重投记账去重跳过: taskId={}, attractionId={}",
                                taskId, attractionId);
                        return;
                    }
                }
            } catch (Exception e) {
                // CW-F2：Redis 异常 fail-open（照常记账）
                log.warn("[EtlChangeEventConsumer] 去重 SETNX 异常 fail-open: taskId={}, err={}",
                        taskId, e.getMessage());
            }
        }
        try {
            if (success) {
                etlTaskService.recordSuccess(taskId);
            } else {
                etlTaskService.recordFailure(taskId, message);
            }
        } catch (Exception e) {
            log.warn("[EtlChangeEventConsumer] 任务进度记账失败（不阻断）: attractionId={}, err={}",
                    attractionId, e.getMessage());
        }
    }

    /** 幂等建组（CC-3a 委托框架骨架两步验证；包内可见=单测直调 seam，生产链路经骨架 consumeOnce 内建组）。 */
    void ensureGroup() {
        skeleton.ensureGroup(spec());
    }

    /**
     * CC-2a③：空闲 PEL 回收（@Scheduled 定时；CC-3a 编排委托框架骨架 XPENDING/XCLAIM，
     * 单条处理复用 {@link #process} 链含 outbox 标记面；多实例宕机遗留 PEL 由存活实例收口）。
     */
    @Scheduled(fixedDelay = 30_000)
    public void reclaimIdlePending() {
        int recovered = skeleton.reclaimIdle(spec(), this::process);
        if (recovered > 0) {
            log.info("[EtlChangeEventConsumer] 空闲回收完成处理: {}", recovered);
        }
    }
}
