package com.travel.planning.service.writeback;

import com.travel.common.config.GrayReleaseManager;
import com.agentic.framework.etl.event.EventConsumerRegistry;
import com.travel.planning.service.ItineraryDetailCache;
import com.travel.planning.service.itinerary.ItinerarySliceWriter;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessage;
import org.springframework.data.redis.connection.stream.PendingMessages;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * HC-5：writeback ETL 类副作用的异步消费组（Stream {@link #streamKey()}，E-15 选型）。
 *
 * <p>消费语义：每条事件执行 会话知识切片写回（writeAfterGenerated）+ 行程详情缓存失效（evict）
 * 后 XACK；<b>消费失败不 ACK 留待重投</b>；同一事件累计消费失败 ≥{@link #DLQ_AFTER_DELIVERIES}
 * 次转死信日志 <b>[EventDLQ]</b> 并 ACK（终止重投循环，人工按日志处置）。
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
    private final ItinerarySliceWriter sliceWriter;
    private final ItineraryDetailCache itineraryDetailCache;
    /** D-2b 灰度暂停门（enabled() 键缺失回落 false，故 yml 须显式 true） */
    private final GrayReleaseManager gray;
    /** AK-1b：消费者注册中心（统一观测面，行为等价挂接） */
    private final EventConsumerRegistry consumerRegistry;
    /** CA-4c③：死信队列读写（达限死信从日志升格入队） */
    private final com.agentic.framework.etl.event.EventDlqStore dlqStore;
    /** CC-3a：消费循环骨架（框架编排面：read/ACK/两步建组/XCLAIM 回收收敛；键/组/消费者名/
     * 回收参数经 Spec 传入，单条业务语义——eventId 去重/死信/切片写回——经 handler 留本类） */
    private final com.agentic.framework.etl.core.StreamConsumerSkeleton skeleton;
    /** CH-C1②：stream 键经 RedisStreamEventBus.streamKeyOf 单源派生（ns=travel 宿主逐字节=旧字面） */
    private final org.springframework.core.env.Environment environment;

    /** CC-3a：消费规格（流键/组/消费者名常量面 + CA-4c 回收参数）。 */
    private com.agentic.framework.etl.core.StreamConsumerSkeleton.Spec spec() {
        return new com.agentic.framework.etl.core.StreamConsumerSkeleton.Spec(
                streamKey(), GROUP, CONSUMER_NAME, RECLAIM_IDLE_MS, RECLAIM_BATCH);
    }

    /** AK-1b：启动时注册至 EventConsumerRegistry（观测面挂接；触发逻辑零改动=P0⑲）。 */
    @PostConstruct
    public void registerToConsumerRegistry() {
        consumerRegistry.register("redis-stream", CONSUMER_KEY, GRAY_KEY,
                () -> log.info("[WritebackConsumer] registry start 协调（实际暂停门=gray 键 {}）", GRAY_KEY),
                () -> log.info("[WritebackConsumer] registry stop 协调（实际暂停门=gray 键 {}）", GRAY_KEY),
                () -> gray != null && gray.enabled(GRAY_KEY));
    }

    /** AR-5：注册中心 consumerKey（与注册行同源；AK-3d 计数打点用）。 */
    static final String CONSUMER_KEY = "writeback-redis";

    /**
     * 消费一轮（生产由 @Scheduled 轮询；单测直接调用）。
     *
     * <p>CC-3a：gray 门留宿主（R2-1 差异②参数化面）；轮询/建组/读取/ACK 编排委托框架骨架，
     * 单条业务语义（eventId 去重/切片写回/死信）经 {@link #process} 注入。</p>
     *
     * @return 本轮成功处理（已 ACK）条数
     */
    @Scheduled(fixedDelay = 2000)
    public long consumeOnce() {
        if (!gray.enabled(GRAY_KEY)) {
            return 0;
        }
        return skeleton.consumeOnce(spec(), this::process);
    }

    /** 单条处理：切片写回 + 缓存失效；返回 true 由骨架 ACK（CC-3a）；失败不 ACK 重投，达上限转死信 */
    private boolean process(MapRecord<String, Object, Object> record) {
        Map<Object, Object> fields = record.getValue();
        String sessionId = String.valueOf(fields.getOrDefault("sessionId", ""));
        long itineraryId;
        String content = String.valueOf(fields.getOrDefault("content", ""));
        try {
            itineraryId = Long.parseLong(String.valueOf(fields.get("itineraryId")));
        } catch (Exception parseError) {
            // 载荷不可解析属不可恢复错误：转死信入队，骨架 ACK（CC-3a），避免永久毒消息
            // CJ-C2：业务键组装点迁业务侧（WritebackEventFields；信封 schema=宿主定义）
            log.error("[EventDLQ] 载荷不可解析，ACK 丢弃: record={}, fields={}", record.getId(), fields);
            dlqStore.enqueue(String.valueOf(fields.get("eventId")), "payload-unparseable",
                    Map.of(WritebackEventFields.SESSION_ID, sessionId,
                            WritebackEventFields.ITINERARY_ID, "0",
                            WritebackEventFields.CONTENT, content));
            consumerRegistry.recordRejected(CONSUMER_KEY);
            return true;
        }
        // CB-1a/E-133：eventId 幂等去重三段式——①hasKey 只读预检（已处理快速跳过防重复
        // 跑 sliceWriter；快速路径保留=R3-3 两全判例）②执行业务③业务/DLQ 终态后置 SETNX
        // 写入（TTL 24h；瞬态失败不标记留待重投=修复先标记后执行的瞬态丢事件向量；历史
        // 消息缺 eventId 字段=跳过去重天然兼容；重复事件 ACK 计已处理=幂等重放面）
        String eventId = fields.get("eventId") == null ? null : String.valueOf(fields.get("eventId"));
        if (eventId != null && !eventId.isBlank()) {
            Boolean alreadyConsumed = redisTemplate.hasKey(streamKey() + ":consumed:" + eventId);
            if (Boolean.TRUE.equals(alreadyConsumed)) {
                log.info("[WritebackConsumer] eventId 重复消费去重 ACK: record={}, eventId={}",
                        record.getId(), eventId);
                return true; // 骨架 ACK（CC-3a）
            }
        }
        try {
            sliceWriter.writeAfterGenerated(sessionId, itineraryId, content);
            if (itineraryDetailCache != null) {
                itineraryDetailCache.evict(itineraryId);
            }
            markConsumed(eventId);
            log.info("[WritebackConsumer] 事件已消费: record={}, itineraryId={}", record.getId(), itineraryId);
            consumerRegistry.recordConsumed(CONSUMER_KEY);
            return true;
        } catch (Exception e) {
            long attempts = deliveryCount(record.getId());
            if (attempts >= DLQ_AFTER_DELIVERIES) {
                log.error("[EventDLQ] 消费失败已达 {} 次，转死信入队并 ACK: record={}, "
                                + "itineraryId={}, error={}", attempts, record.getId(), itineraryId, e.getMessage());
                dlqStore.enqueue(eventId, "deliveries-exhausted:" + e.getMessage(),
                        Map.of(WritebackEventFields.SESSION_ID, sessionId,
                                WritebackEventFields.ITINERARY_ID, String.valueOf(itineraryId),
                                WritebackEventFields.CONTENT, content));
                markConsumed(eventId);
                consumerRegistry.recordRejected(CONSUMER_KEY);
                // 已转死信，骨架 ACK：计为已处理（终止重投循环；死信队列+日志双处置面）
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
        redisTemplate.opsForValue().setIfAbsent(streamKey() + ":consumed:" + eventId, "1", CONSUMED_TTL);
    }

    /**
     * CA-4c②：空闲 PEL 回收（@Scheduled 定时；gray 门留宿主，编排委托框架骨架
     * XPENDING 范围盘点+XCLAIM 领回两步，复用 process 链含幂等去重/死信面）。
     */
    @Scheduled(fixedDelay = 30_000)
    public void reclaimIdlePending() {
        if (!gray.enabled(GRAY_KEY)) {
            return;
        }
        int recovered = skeleton.reclaimIdle(spec(), this::process);
        if (recovered > 0) {
            log.info("[WritebackConsumer] 空闲回收完成处理: {}", recovered);
        }
    }

    /** 查询该事件在 PEL 中的累计投递次数（查询失败按 1 处理——首次投递语义）。 */
    private long deliveryCount(RecordId id) {
        try {
            PendingMessages pending = redisTemplate.opsForStream().pending(
                    streamKey(), GROUP, Range.closed(id.getValue(), id.getValue()), 10);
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

    /** 幂等建组（CC-3a 委托框架骨架两步验证；包内可见=单测直调 seam，生产链路经骨架 consumeOnce 内建组）。 */
    void ensureGroup() {
        skeleton.ensureGroup(spec());
    }

    /** CH-C1②：键域单源派生（显式 agentic.eventbus.redis.stream-key 优先，ns 缺省 travel）。 */
    private String streamKey() {
        return com.agentic.framework.etl.event.RedisStreamEventBus.streamKeyOf(environment);
    }
}
