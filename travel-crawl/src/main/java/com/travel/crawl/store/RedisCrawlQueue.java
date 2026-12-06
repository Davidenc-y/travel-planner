package com.travel.crawl.store;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.crawl.model.AttractionRaw;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessage;
import org.springframework.data.redis.connection.stream.PendingMessages;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Redis Stream 执行队列（F110-B）：多实例安全（group 消费 + XACK），
 * 0/1 文件队列降级为归档（见 LocalCrawlQueue）。queue-type=redis 时启用。
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "travel.crawl.queue-type", havingValue = "redis")
public class RedisCrawlQueue implements CrawlQueue {

    private static final String STREAM = "crawl:raw:stream";
    private static final String GROUP = "crawl-importers";
    private static final String FIELD = "payload";

    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;
    private final String consumerId = "crawl-" + UUID.randomUUID().toString().substring(0, 8);

    /** BW-4a③：回收认领最小空闲时长 ms（默认 60000；<=0 关闭回收）。包私有 setter=单测直赋（E-4） */
    @Value("${travel.crawl.queue.claim-min-idle-ms:60000}")
    long claimMinIdleMs = 0;

    /** CX-F1 op2：死信阈值（默认 5；<=0 关闭死信转移）。包私有=单测直赋 */
    @Value("${travel.crawl.queue.dlq-threshold:5}")
    long dlqThreshold = 0;

    void setDlqThreshold(long dlqThreshold) {
        this.dlqThreshold = dlqThreshold;
    }

    void setClaimMinIdleMs(long claimMinIdleMs) {
        this.claimMinIdleMs = claimMinIdleMs;
    }

    public RedisCrawlQueue(ObjectMapper mapper, StringRedisTemplate redis) {
        this.mapper = mapper;
        this.redis = redis;
    }

    /** CX-F1 op2：redis 面死信——计数键 crawl:dlq:{ref}（TTL 7d）≥阈值时
     *  XADD 死信 stream + XDEL 原消息（先 ADD 后 DEL，防删后无档）。 */
    @Override
    public void recordImportFailure(String ref) {
        if (dlqThreshold <= 0 || ref == null || ref.isBlank()) {
            return;
        }
        try {
            String key = "crawl:dlq:" + ref;
            Long count = redis.opsForValue().increment(key);
            redis.expire(key, java.time.Duration.ofDays(7));
            if (count != null && count >= dlqThreshold) {
                redis.opsForStream().add("crawl:raw:dlq",
                        Map.of("ref", ref, "reason", "import-failure-threshold"));
                redis.opsForStream().delete(STREAM, ref);
                redis.delete(key);
                log.warn("[Crawl] redis 队列死信：ref={}（导入失败 ≥ {} 次，XADD dlq + XDEL 原消息）",
                        ref, dlqThreshold);
            }
        } catch (Exception e) {
            log.warn("[Crawl] redis 死信记账失败（不影响主流程）: ref={}, err={}", ref, e.getMessage());
        }
    }

    @Override
    public void enqueue(List<AttractionRaw> items) {
        if (items == null || items.isEmpty()) {
            return;
        }
        try {
            String payload = mapper.writeValueAsString(items);
            // CN-E8：XADD maxlen(10000).approximateTrimming(true)——流无界增长防面
            // （先例实锚：EventDlqStore.java:61 / RedisStreamEventBus.java:75 同款）
            redis.opsForStream().add(
                    org.springframework.data.redis.connection.stream.StreamRecords
                            .string(Collections.singletonMap(FIELD, payload))
                            .withStreamKey(STREAM),
                    org.springframework.data.redis.connection.RedisStreamCommands.XAddOptions
                            .maxlen(10_000L).approximateTrimming(true));
            log.info("[CrawlQueue] Redis 入队: items={}", items.size());
        } catch (Exception e) {
            log.warn("[CrawlQueue] Redis 入队失败: {}", e.getMessage());
        }
    }

    @Override
    public List<CrawlBatch> drain(int maxBatches) {
        ensureGroup();
        List<CrawlBatch> batches = new ArrayList<>(reclaimIdle());
        try {
            List<MapRecord<String, Object, Object>> records = redis.opsForStream().read(
                    Consumer.from(GROUP, consumerId),
                    StreamReadOptions.empty().count(maxBatches),
                    StreamOffset.create(STREAM, ReadOffset.lastConsumed()));
            if (records == null) {
                return batches;
            }
            for (MapRecord<String, Object, Object> record : records) {
                Object payload = record.getValue().get(FIELD);
                if (payload == null) {
                    continue;
                }
                List<AttractionRaw> items = mapper.readValue(
                        String.valueOf(payload),
                        mapper.getTypeFactory().constructCollectionType(List.class, AttractionRaw.class));
                batches.add(new CrawlBatch(record.getId().getValue(), items == null ? List.of() : items));
            }
        } catch (Exception e) {
            log.warn("[CrawlQueue] Redis drain 失败: {}", e.getMessage());
        }
        return batches;
    }

    @Override
    public void ack(String ref) {
        try {
            redis.opsForStream().acknowledge(STREAM, GROUP, ref);
            // CN-E8：ack 后 XDEL 该 id——stream 长度收敛（pending 已清=条目无保留价值）
            redis.opsForStream().delete(STREAM, ref);
        } catch (Exception e) {
            log.warn("[CrawlQueue] Redis ack 失败: {}", e.getMessage());
        }
    }

    @Override
    public int pendingCount() {
        try {
            // BW-4a③：改 XPENDING summary total（原 XLEN 含未投递新消息，非"待处理"语义）
            return (int) redis.opsForStream().pending(STREAM, GROUP).getTotalPendingMessages();
        } catch (Exception e) {
            return 0;
        }
    }

    /**
     * BW-4a③：回收=XPENDING(range≤10)+XCLAIM 空闲消息（minIdle=travel.crawl.queue.claim-min-idle-ms，
     * 默认 60000、<=0 关闭）。认领记录并入本轮 drain 返回（消费者 PEL 归属本实例，经既有
     * ack 通道确认）；崩溃残留=下轮重认领，导入按 attractionId 幂等 upsert 兜底重复。
     */
    private List<CrawlBatch> reclaimIdle() {
        if (claimMinIdleMs <= 0) {
            return List.of();
        }
        List<CrawlBatch> out = new ArrayList<>();
        try {
            PendingMessages pending = redis.opsForStream().pending(
                    STREAM, GROUP, Range.closed("0", "+"), 10);
            if (pending == null || pending.isEmpty()) {
                return out;
            }
            List<RecordId> ids = new ArrayList<>();
            for (PendingMessage pm : pending) {
                if (pm.getElapsedTimeSinceLastDelivery().toMillis() >= claimMinIdleMs) {
                    ids.add(pm.getId());
                }
            }
            if (ids.isEmpty()) {
                return out;
            }
            List<MapRecord<String, Object, Object>> claimed = redis.opsForStream().claim(
                    STREAM, GROUP, consumerId, java.time.Duration.ofMillis(claimMinIdleMs),
                    ids.toArray(RecordId[]::new));
            if (claimed == null) {
                return out;
            }
            for (MapRecord<String, Object, Object> record : claimed) {
                Object payload = record.getValue().get(FIELD);
                if (payload == null) {
                    ack(record.getId().getValue());
                    continue;
                }
                List<AttractionRaw> items = mapper.readValue(
                        String.valueOf(payload),
                        mapper.getTypeFactory().constructCollectionType(List.class, AttractionRaw.class));
                out.add(new CrawlBatch(record.getId().getValue(), items == null ? List.of() : items));
            }
            log.info("[CrawlQueue] 回收认领: {} 条空闲消息并入本轮 drain", out.size());
        } catch (Exception e) {
            log.warn("[CrawlQueue] 回收失败（不影响本轮 drain）: {}", e.getMessage());
        }
        return out;
    }

    private void ensureGroup() {
        try {
            redis.opsForStream().createGroup(STREAM, GROUP);
        } catch (Exception e) {
            // BUSYGROUP：已存在则忽略
        }
    }
}
