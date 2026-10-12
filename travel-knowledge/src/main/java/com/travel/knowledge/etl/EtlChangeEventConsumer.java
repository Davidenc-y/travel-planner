package com.travel.knowledge.etl;

import com.agentic.framework.etl.core.ChangeBatch;
import com.agentic.framework.etl.core.ChannelResult;
import com.agentic.framework.etl.core.EtlChannel;
import com.travel.knowledge.repository.EtlOutboxMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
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
 * <p>消费组 {@link #GROUP} 消费 {@link #streamKey()}：每条事件按 attractionId 调
 * {@link AttractionEtlService#reindexOne}（幂等 upsert ES/Milvus）；处理成功后<b>先标记
 * outbox consumed=1（DG-3c-fix，PD-1 断言①）再 XACK</b>；异常不 ACK 留待重投
 * （方案 §五 DG-3c 语义）。目标景点已不存在视为已处理并 ACK（避免毒消息空转）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@Component
public class EtlChangeEventConsumer {

    /** 变更事件 Stream key（生产端见 EtlOutboxService.STREAM_KEY） */
    /**
     * @deprecated BL-3c 起 stream 键实例派生（streamKey()，ns=travel 时逐字节同值）；
     *             保留=改造前字面量等价锚（测试桩引用面）。
     */
    @Deprecated
    public static final String STREAM_KEY = EtlOutboxService.STREAM_KEY;

    private final org.springframework.core.env.Environment environment;

    /** BL-3c（R3）：ns 派生 stream 键（与生产端 EtlOutboxService.streamKey() 同构同值）。 */
    private String streamKey() {
        return com.agentic.framework.cache.core.RedisKeyRegistry.resolveNamespace(environment) + ":etl:changes";
    }
    /** 消费组名 */
    public static final String GROUP = "etl-reindex-group";
    /** 本实例消费者名 */
    public static final String CONSUMER_NAME = "knowledge-1";

    private final StringRedisTemplate redisTemplate;
    /** S-E4：建组一次性标志——成功（含 BUSYGROUP=组已存在）后不再逐轮 XGROUP CREATE */
    private final java.util.concurrent.atomic.AtomicBoolean groupEnsured = new java.util.concurrent.atomic.AtomicBoolean(false);
    /** BF-7a 后主链路经 channels 通道化；本字段保留=通道内部件的直接观察面与既有构造锚 */
    private final AttractionEtlService etlService;
    /** DG-3c-fix：消费成功后回写 outbox consumed 标记 */
    private final EtlOutboxMapper outboxMapper;
    /** BG-7（E-72 两步法）：Spring 原生 Map 注入全部 EtlChannel（key=beanName）——通道收集点位 */
    private final Map<String, EtlChannel> channelsByBeanName;
    /** BG-7（E-72 两步法）：按 EtlChannel.name()（es-milvus-reindex/cache-invalidate）re-key 的业务索引——beanName 不再做业务键 */
    private final Map<String, EtlChannel> channelsByName;

    /**
     * BG-7（E-72 两步法）：显式构造器承接 re-key——Spring Map 注入（key=beanName）后按
     * EtlChannel.name() 重建业务索引（重复通道名 warn 保留先到）。构造器收口等价于
     * 方案 @PostConstruct 形态（直构单测路径 @PostConstruct 不触发，r9 同披露）。
     * 应用次序仍按 order() 排序（process 内），name() 仅作索引键不改变执行次序语义。
     */
    public EtlChangeEventConsumer(StringRedisTemplate redisTemplate,
                                  AttractionEtlService etlService,
                                  EtlOutboxMapper outboxMapper,
                                  Map<String, EtlChannel> channelsByBeanName,
                                  org.springframework.core.env.Environment environment) {
        this.redisTemplate = redisTemplate;
        this.environment = environment;
        this.etlService = etlService;
        this.outboxMapper = outboxMapper;
        this.channelsByBeanName = channelsByBeanName == null ? Map.of() : channelsByBeanName;
        Map<String, EtlChannel> byName = new LinkedHashMap<>();
        this.channelsByBeanName.forEach((beanName, channel) -> {
            if (byName.putIfAbsent(channel.name(), channel) != null) {
                log.warn("[EtlChangeEventConsumer] 通道名 '{}' (bean={}) 重复注册，保留先到实现", channel.name(), beanName);
            }
        });
        this.channelsByName = byName;
    }

    /**
     * 消费一轮（生产由 @Scheduled 轮询；单测直接调用）。
     *
     * @return 本轮成功处理（已 ACK）条数
     */
    @Scheduled(fixedDelay = 5000)
    public long consumeOnce() {
        ensureGroup();
        List<MapRecord<String, Object, Object>> records = redisTemplate.opsForStream().read(
                Consumer.from(GROUP, CONSUMER_NAME),
                StreamOffset.create(STREAM_KEY, ReadOffset.lastConsumed()));
        if (records == null || records.isEmpty()) {
            return 0;
        }
        long processed = 0;
        for (MapRecord<String, Object, Object> record : records) {
            if (process(record)) {
                processed++;
            }
        }
        return processed;
    }

    /**
     * 单条处理（BF-7a 通道化）：ChangeBatch → 按 order 依次过 EtlChannel 通道 →
     * 标记 outbox consumed=1（DG-3c-fix）→ XACK；任一通道 success=false 不 ACK 留待重投
     * （缓存通道自愈 fail-open 恒 success=true，见 CacheInvalidateEtlChannel 契约）。
     */
    private boolean process(MapRecord<String, Object, Object> record) {
        String attractionId = String.valueOf(record.getValue().get("attractionId"));
        Object changeType = record.getValue().get("changeType");
        try {
            // E-33 等价载体：version 现网流无此字段（-1 占位）；payload=changeType
            ChangeBatch batch = new ChangeBatch(attractionId, -1L,
                    changeType == null ? "" : String.valueOf(changeType));
            List<EtlChannel> ordered = channelsByName.values().stream()
                    .sorted(Comparator.comparingInt(EtlChannel::order))
                    .toList();
            for (EtlChannel channel : ordered) {
                ChannelResult result = channel.apply(batch);
                if (!result.success()) {
                    log.warn("[EtlChangeEventConsumer] 通道 {} 应用失败不 ACK（留待重投）: record={}, attractionId={}, msg={}",
                            channel.name(), record.getId(), attractionId, result.message());
                    return false;
                }
            }
            // DG-3c-fix：XACK 前标记 outbox consumed=1（PD-1 断言①；markConsumed 异常同走不 ACK 重投）
            outboxMapper.markConsumed(Long.parseLong(attractionId));
            redisTemplate.opsForStream().acknowledge(streamKey(), GROUP, record.getId());
            log.info("[EtlChangeEventConsumer] 事件已消费并重索引: record={}, attractionId={}, channels={}",
                    record.getId(), attractionId, ordered.stream().map(EtlChannel::name).toList());
            return true;
        } catch (Exception e) {
            log.warn("[EtlChangeEventConsumer] 消费失败不 ACK（留待重投）: record={}, attractionId={}, err={}",
                    record.getId(), attractionId, e.getMessage());
            return false;
        }
    }

    /** 幂等建组（BUSYGROUP 视为已存在；建组从 0 起读，兜底通道不漏早期事件） */
    /** S-E4：包内可见（单测直调） */
    void ensureGroup() {
        if (groupEnsured.get()) {
            return; // 建组一次性：成功（含 BUSYGROUP）后轮询不再发 XGROUP CREATE
        }
        try {
            redisTemplate.opsForStream().createGroup(streamKey(), ReadOffset.from("0"), GROUP);
            groupEnsured.set(true);
        } catch (Exception e) {
            log.debug("[EtlChangeEventConsumer] 建组跳过（通常为组已存在）: {}", e.getMessage());
            // BUSYGROUP=组已存在，同样视为建组完成（S-E4）
            groupEnsured.set(true);
        }
    }
}
