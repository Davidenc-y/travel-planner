package com.travel.crawl.store;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.crawl.config.CrawlProperties;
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
import java.util.concurrent.ConcurrentHashMap;

/**
 * Redis Stream 执行队列（F110-B）：多实例安全（group 消费 + XACK），
 * 0/1 文件队列降级为归档（见 LocalCrawlQueue）。queue-type=redis 时启用。
 * CY-D2 op b2：drain/reclaim 把消息载荷落成 {@code {fileDir}/0_<消息号去连字符>_attractions_raws.json}
 * （与 LocalCrawlFileStore 的 0_ 文件形态对齐），ref=文件绝对路径——不再把流消息号当文件路径；
 * 路径→消息号映射（内存）供 ack/recordImportFailure 取回，映射缺位回退按消息号原样处理。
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
    private final CrawlProperties props;
    /** CY-D2 op b2：文件路径 → 流消息号（ack/recordImportFailure 经它取回；ack 完成后移除） */
    private final ConcurrentHashMap<String, String> refToMsgId = new ConcurrentHashMap<>();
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

    public RedisCrawlQueue(ObjectMapper mapper, StringRedisTemplate redis, CrawlProperties props) {
        this.mapper = mapper;
        this.redis = redis;
        this.props = props;
    }

    /** CX-F1 op2：redis 面死信——计数键 crawl:dlq:{ref}（TTL 7d）≥阈值时
     *  XADD 死信 stream + XDEL 原消息（先 ADD 后 DEL，防删后无档）。 */
    @Override
    public void recordImportFailure(String ref) {
        if (dlqThreshold <= 0 || ref == null || ref.isBlank()) {
            return;
        }
        try {
            // CY-D2 op b2：ref=文件路径时经映射取回消息号（失败≠完成，映射保留供后续 ack；
            // 映射缺位回退按 ref 原样=直传消息号面兼容）
            String msgId = refToMsgId.getOrDefault(ref, ref);
            String key = "crawl:dlq:" + msgId;
            Long count = redis.opsForValue().increment(key);
            redis.expire(key, java.time.Duration.ofDays(7));
            if (count != null && count >= dlqThreshold) {
                // CY-D2 op3：死信流同款 maxlen 防面（主流 CN-E8 同款；原先无界增长）
                redis.opsForStream().add("crawl:raw:dlq",
                        Map.of("ref", msgId, "reason", "import-failure-threshold"),
                        org.springframework.data.redis.connection.RedisStreamCommands.XAddOptions
                                .maxlen(10_000L).approximateTrimming(true));
                redis.opsForStream().delete(STREAM, msgId);
                redis.delete(key);
                log.warn("[Crawl] redis 队列死信：ref={}（导入失败 ≥ {} 次，XADD dlq + XDEL 原消息）",
                        msgId, dlqThreshold);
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
            // CY-D2 op4：入队失败不再静默吞——上抛 UncheckedIOException，doRound 既有 catch 计入 failed
            throw new java.io.UncheckedIOException(
                    new java.io.IOException("crawl queue enqueue failed: " + e.getMessage(), e));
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
                // CY-D2 op b2：载荷落 0_ 文件，ref=文件绝对路径（不再把消息号当路径）
                batches.add(new CrawlBatch(
                        materializeBatchFile(record.getId().getValue(), String.valueOf(payload)),
                        items == null ? List.of() : items));
            }
        } catch (Exception e) {
            log.warn("[CrawlQueue] Redis drain 失败: {}", e.getMessage());
        }
        return batches;
    }

    @Override
    public void ack(String ref) {
        // CY-D2 op b2：ref=文件路径——经映射取回流消息号再 XACK/XDEL（完成后移除映射；
        // 映射缺位（直传消息号/历史 ref）回退按原样处理）
        String msgId = refToMsgId.remove(ref);
        if (msgId == null) {
            msgId = ref;
        }
        try {
            redis.opsForStream().acknowledge(STREAM, GROUP, msgId);
            // CN-E8：ack 后 XDEL 该 id——stream 长度收敛（pending 已清=条目无保留价值）
            redis.opsForStream().delete(STREAM, msgId);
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
                // CY-D2 op b2：同 drain——载荷落 0_ 文件，ref=文件绝对路径
                out.add(new CrawlBatch(
                        materializeBatchFile(record.getId().getValue(), String.valueOf(payload)),
                        items == null ? List.of() : items));
            }
            log.info("[CrawlQueue] 回收认领: {} 条空闲消息并入本轮 drain", out.size());
        } catch (Exception e) {
            log.warn("[CrawlQueue] 回收失败（不影响本轮 drain）: {}", e.getMessage());
        }
        return out;
    }

    /** CY-D2 op b2：消息载荷落成 {@code {fileDir}/0_<消息号去连字符>_attractions_raws.json}
     *  （原子写 tmp→move，形态与 LocalCrawlFileStore.append/isPending 对齐）并登记路径→消息号映射。
     *  同消息号重认领=同文件名幂等覆盖。file-dir 空缺=显性失败（CY-D1 单源语义，Redis 模式同需导入目录）。 */
    private String materializeBatchFile(String msgId, String payload) {
        String configured = props.getFileDir();
        if (configured == null || configured.isBlank()) {
            throw new IllegalStateException(
                    "travel.crawl.file-dir 未配置：请设置环境变量 ETL_IMPORT_BASE_DIR（Redis 队列模式同样需要导入目录）");
        }
        java.nio.file.Path dir = java.nio.file.Path.of(configured).toAbsolutePath().normalize();
        try {
            java.nio.file.Files.createDirectories(dir);
            java.nio.file.Path target = dir.resolve("0_" + msgId.replace("-", "") + "_attractions_raws.json");
            java.nio.file.Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
            java.nio.file.Files.writeString(tmp, payload);
            java.nio.file.Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            refToMsgId.put(target.toString(), msgId);
            return target.toString();
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(
                    new java.io.IOException("crawl queue batch materialize failed: " + e.getMessage(), e));
        }
    }

    private void ensureGroup() {
        try {
            redis.opsForStream().createGroup(STREAM, GROUP);
        } catch (Exception e) {
            // BUSYGROUP：已存在则忽略
        }
    }
}
