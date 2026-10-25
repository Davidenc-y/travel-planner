package com.travel.planning.service.writeback;

import com.travel.common.config.GrayReleaseManager;
import com.travel.common.event.EventConsumerRegistry;
import com.travel.planning.service.ItineraryDetailCache;
import com.travel.planning.service.itinerary.ItinerarySliceWriter;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessage;
import org.springframework.data.redis.connection.stream.PendingMessages;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamInfo;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * HC-5：writeback ETL 类副作用的异步消费组（Stream {@link #STREAM_KEY}，E-15 选型）。
 *
 * <p>消费语义：每条事件执行 会话知识切片写回（writeAfterGenerated）+ 行程详情缓存失效（evict）
 * 后 XACK；<b>消费失败不 ACK 留待重投</b>；同一事件累计消费失败 ≥{@link #DLQ_AFTER_DELIVERIES}
 * 次转死信日志 <b>[WritebackDLQ]</b> 并 ACK（终止重投循环，人工按日志处置）。
 * 幂等性：切片写回与缓存 evict 均可安全重复执行。灰度暂停开关
 * {@code gray.writeback-consumer.enabled}（D-2b，yml 显式 true=现状消费行为；false=轮询头
 * 直接空转返回 0，Stream 积压人工应急门）。</p>
 *
 * <p>AK-1b：挂接 {@link EventConsumerRegistry} 统一观测面（{@link PostConstruct} 注册
 * channel/consumerKey/gray 键/启停动作）；<b>触发逻辑逐字保留</b>（@Scheduled 轮询头+
 * gray 门零改动=P0⑲）——本消费者实际暂停机制仍为既有 gray 键，registry 启停动作
 * 为观测面协调声明（INFO 日志+运行态翻转），行为等价。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WritebackEventConsumer {

    /** writeback 事件 Stream key（生产端见 WritebackEventPublisher.STREAM_KEY） */
    public static final String STREAM_KEY = WritebackEventPublisher.STREAM_KEY;
    /** 消费组名 */
    public static final String GROUP = "writeback-worker";
    /** CA-4c②：空闲回收阈值（idle>60s 领回重处理；R2-1 定值） */
    static final long RECLAIM_IDLE_MS = 60_000L;
    /** CA-4c②：单轮回收批量上限 */
    static final int RECLAIM_BATCH = 50;
    /** CA-4c④：eventId 幂等去重 TTL（24h） */
    static final java.time.Duration CONSUMED_TTL = java.time.Duration.ofHours(24);

    /** CA-4c①/E-130：消费者名实例化（hostname-PID 后缀；静态共名 planning-1 退役——
     * 多实例同名消费面收口；消费者名累积=组观测噪音非泄漏，PEL 回收唯一依赖空闲回收，
     * 禁 DELCONSUMER=R5-2 判例）。 */
    static String buildConsumerName() {
        String host;
        try {
            host = java.net.InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            host = "unknown-host";
        }
        return "planning-" + host + "-" + ProcessHandle.current().pid();
    }

    /** 本实例消费者名（每 JVM 一次性求值；实例名唯一单测直连点） */
    public static final String CONSUMER_NAME = buildConsumerName();
    /** 消费失败重投上限（达到即转死信日志并 ACK） */
    private static final int DLQ_AFTER_DELIVERIES = 3;
    /** D-2b 灰度暂停键（与 GrayReleaseManager.KNOWN_KEYS 登记字面一致） */
    public static final String GRAY_KEY = "gray.writeback-consumer.enabled";

    private final StringRedisTemplate redisTemplate;
    /** S-E4/CB-1b：建组一次性标志——两步验证确认（createGroup 成功或 XINFO 组已存在）后不再逐轮 XGROUP CREATE */
    private final java.util.concurrent.atomic.AtomicBoolean groupEnsured = new java.util.concurrent.atomic.AtomicBoolean(false);
    private final ItinerarySliceWriter sliceWriter;
    private final ItineraryDetailCache itineraryDetailCache;
    /** D-2b 灰度暂停门（enabled() 键缺失回落 false，故 yml 须显式 true） */
    private final GrayReleaseManager gray;
    /** AK-1b：消费者注册中心（统一观测面，行为等价挂接） */
    private final EventConsumerRegistry consumerRegistry;
    /** CA-4c③：死信队列读写（达限死信从日志升格入队） */
    private final com.travel.common.event.WritebackDlqStore dlqStore;

    /** AK-1b：启动时注册至 EventConsumerRegistry（观测面挂接；触发逻辑零改动=P0⑲）。 */
    @PostConstruct
    public void registerToConsumerRegistry() {
        consumerRegistry.register("redis-stream", CONSUMER_KEY, GRAY_KEY,
                () -> log.info("[WritebackConsumer] registry start 协调（实际暂停门=gray 键 {}）", GRAY_KEY),
                () -> log.info("[WritebackConsumer] registry stop 协调（实际暂停门=gray 键 {}）", GRAY_KEY));
    }

    /** AR-5：注册中心 consumerKey（与注册行同源；AK-3d 计数打点用）。 */
    static final String CONSUMER_KEY = "writeback-redis";

    /**
     * 消费一轮（生产由 @Scheduled 轮询；单测直接调用）。
     *
     * @return 本轮成功处理（已 ACK）条数
     */
    @Scheduled(fixedDelay = 2000)
    public long consumeOnce() {
        if (!gray.enabled(GRAY_KEY)) {
            return 0;
        }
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

    /** 单条处理：切片写回 + 缓存失效 → XACK；失败不 ACK 重投，达上限转死信日志并 ACK */
    private boolean process(MapRecord<String, Object, Object> record) {
        Map<Object, Object> fields = record.getValue();
        String sessionId = String.valueOf(fields.getOrDefault("sessionId", ""));
        long itineraryId;
        String content = String.valueOf(fields.getOrDefault("content", ""));
        try {
            itineraryId = Long.parseLong(String.valueOf(fields.get("itineraryId")));
        } catch (Exception parseError) {
            // 载荷不可解析属不可恢复错误：转死信入队并 ACK，避免永久毒消息
            log.error("[WritebackDLQ] 载荷不可解析，ACK 丢弃: record={}, fields={}", record.getId(), fields);
            dlqStore.enqueue(String.valueOf(fields.get("eventId")), "payload-unparseable",
                    sessionId, "0", content);
            redisTemplate.opsForStream().acknowledge(STREAM_KEY, GROUP, record.getId());
            consumerRegistry.recordRejected(CONSUMER_KEY);
            return true;
        }
        // CB-1a/E-133：eventId 幂等去重三段式——①hasKey 只读预检（已处理快速跳过防重复
        // 跑 sliceWriter；快速路径保留=R3-3 两全判例）②执行业务③业务/DLQ 终态后置 SETNX
        // 写入（TTL 24h；瞬态失败不标记留待重投=修复先标记后执行的瞬态丢事件向量；历史
        // 消息缺 eventId 字段=跳过去重天然兼容；重复事件 ACK 计已处理=幂等重放面）
        String eventId = fields.get("eventId") == null ? null : String.valueOf(fields.get("eventId"));
        if (eventId != null && !eventId.isBlank()) {
            Boolean alreadyConsumed = redisTemplate.hasKey(STREAM_KEY + ":consumed:" + eventId);
            if (Boolean.TRUE.equals(alreadyConsumed)) {
                log.info("[WritebackConsumer] eventId 重复消费去重 ACK: record={}, eventId={}",
                        record.getId(), eventId);
                redisTemplate.opsForStream().acknowledge(STREAM_KEY, GROUP, record.getId());
                return true;
            }
        }
        try {
            sliceWriter.writeAfterGenerated(sessionId, itineraryId, content);
            if (itineraryDetailCache != null) {
                itineraryDetailCache.evict(itineraryId);
            }
            markConsumed(eventId);
            redisTemplate.opsForStream().acknowledge(STREAM_KEY, GROUP, record.getId());
            log.info("[WritebackConsumer] 事件已消费: record={}, itineraryId={}", record.getId(), itineraryId);
            consumerRegistry.recordConsumed(CONSUMER_KEY);
            return true;
        } catch (Exception e) {
            long attempts = deliveryCount(record.getId());
            if (attempts >= DLQ_AFTER_DELIVERIES) {
                log.error("[WritebackDLQ] 消费失败已达 {} 次，转死信入队并 ACK: record={}, "
                                + "itineraryId={}, error={}", attempts, record.getId(), itineraryId, e.getMessage());
                dlqStore.enqueue(eventId, "deliveries-exhausted:" + e.getMessage(),
                        sessionId, String.valueOf(itineraryId), content);
                redisTemplate.opsForStream().acknowledge(STREAM_KEY, GROUP, record.getId());
                markConsumed(eventId);
                consumerRegistry.recordRejected(CONSUMER_KEY);
                // 已转死信并 ACK：计为已处理（终止重投循环；死信队列+日志双处置面）
                return true;
            }
            log.warn("[WritebackConsumer] 消费失败不 ACK（留待重投 {}/{}）: record={}, itineraryId={}, error={}",
                    attempts, DLQ_AFTER_DELIVERIES, record.getId(), itineraryId, e.getMessage());
            return false;
        }
    }

    /** CB-1a/E-133：终态后置幂等标记（仅业务成功与 DLQ 两终态调用；瞬态失败路径不标记留重投）。 */
    private void markConsumed(String eventId) {
        if (eventId == null || eventId.isBlank()) {
            return;
        }
        redisTemplate.opsForValue().setIfAbsent(STREAM_KEY + ":consumed:" + eventId, "1", CONSUMED_TTL);
    }

    /**
     * CA-4c②：空闲 PEL 回收（@Scheduled 定时；R2-1 保底形态=XPENDING 范围盘点+
     * XCLAIM 领回两步，与 XAUTOCLAIM 等价语义——idle>60s 的消息领回本消费者重处理，
     * 复用消费组与 process 链含幂等去重/死信面）。
     */
    @Scheduled(fixedDelay = 30_000)
    public void reclaimIdlePending() {
        if (!gray.enabled(GRAY_KEY)) {
            return;
        }
        ensureGroup();
        try {
            PendingMessages pending = redisTemplate.opsForStream().pending(
                    STREAM_KEY, GROUP, Range.unbounded(), RECLAIM_BATCH);
            if (pending == null) {
                return;
            }
            List<RecordId> idle = new java.util.ArrayList<>();
            for (PendingMessage pm : pending) {
                if (pm.getElapsedTimeSinceLastDelivery().toMillis() > RECLAIM_IDLE_MS) {
                    idle.add(pm.getId());
                }
            }
            if (idle.isEmpty()) {
                return;
            }
            List<MapRecord<String, Object, Object>> claimed = redisTemplate.opsForStream().claim(
                    STREAM_KEY, GROUP, CONSUMER_NAME, java.time.Duration.ofMillis(RECLAIM_IDLE_MS),
                    idle.toArray(new RecordId[0]));
            int recovered = 0;
            if (claimed != null) {
                for (MapRecord<String, Object, Object> record : claimed) {
                    if (process(record)) {
                        recovered++;
                    }
                }
            }
            log.info("[WritebackConsumer] 空闲回收: 候选={}, 领回={}, 完成处理={}",
                    idle.size(), claimed == null ? 0 : claimed.size(), recovered);
        } catch (Exception e) {
            log.debug("[WritebackConsumer] 空闲回收跳过: {}", e.getMessage());
        }
    }

    /** 查询该事件在 PEL 中的累计投递次数（查询失败按 1 处理——首次投递语义）。 */
    private long deliveryCount(RecordId id) {
        try {
            PendingMessages pending = redisTemplate.opsForStream().pending(
                    STREAM_KEY, GROUP, Range.closed(id.getValue(), id.getValue()), 10);
            if (pending != null) {
                for (PendingMessage pm : pending) {
                    if (id.equals(pm.getId())) {
                        return pm.getTotalDeliveryCount();
                    }
                }
            }
        } catch (Exception e) {
            log.debug("[WritebackConsumer] PEL 查询失败（按首次投递处理）: {}", e.getMessage());
        }
        return 1;
    }

    /** 幂等建组（CB-1b/R4-3 两步验证：createGroup 异常不再无脑置 true——XINFO GROUPS
     * 核组存在性，存在=建组完成，不存在=留下轮重试；BUSYGROUP 字面匹配脆弱面退役；
     * 建组从 0 起读，兜底通道不漏早期事件）。
 S-E4：包内可见（单测直调） */
    void ensureGroup() {
        if (groupEnsured.get()) {
            return; // 建组一次性：两步验证确认后轮询不再发 XGROUP CREATE
        }
        try {
            redisTemplate.opsForStream().createGroup(STREAM_KEY, ReadOffset.from("0"), GROUP);
            groupEnsured.set(true);
        } catch (Exception e) {
            if (groupExists()) {
                log.debug("[WritebackConsumer] 建组异常但组已存在（BUSYGROUP 语义），建组完成: {}", e.getMessage());
                groupEnsured.set(true);
            } else {
                log.debug("[WritebackConsumer] 建组失败且组不存在，留下轮重试: {}", e.getMessage());
            }
        }
    }

    /** CB-1b/R4-3：XINFO GROUPS 组存在性验证（确定语义零脆弱；查询失败视为不存在留重试）。 */
    private boolean groupExists() {
        try {
            for (StreamInfo.XInfoGroup group : redisTemplate.opsForStream().groups(STREAM_KEY)) {
                if (GROUP.equals(group.groupName())) {
                    return true;
                }
            }
        } catch (Exception e) {
            log.debug("[WritebackConsumer] XINFO GROUPS 验证失败（视为组不存在）: {}", e.getMessage());
        }
        return false;
    }
}
