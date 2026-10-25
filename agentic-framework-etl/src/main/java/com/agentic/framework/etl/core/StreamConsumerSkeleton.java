package com.agentic.framework.etl.core;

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
import org.springframework.data.redis.core.StreamOperations;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Redis Stream 消费组循环骨架（CC-3a，中立编排件）：消费读取→逐条委托→成功 ACK/失败不 ACK
 * 留待重投 + 两步建组验证 + XPENDING/XCLAIM 空闲回收。
 *
 * <p>宿主差异参数化（R2-1 三差异确认面）：轮询间隔由宿主 @Scheduled 决定；可选门控由宿主在
 * 委托前自行判断；单条业务语义经 {@link RecordHandler} 注入。本类无状态编排（建组一次性标志
 * 按 键|组 键控内部持有）、零 Spring 注解零业务键（E-126）；键/组/消费者名/回收参数全部来自
 * 宿主传入 {@link Spec}。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
public class StreamConsumerSkeleton {

    /** 消费规格（流键/消费组/消费者名/空闲回收阈值与批量上限——宿主侧常量面） */
    public record Spec(String streamKey, String group, String consumerName,
                       long reclaimIdleMs, int reclaimBatch) {
    }

    /** 单条业务处理（业务语义留宿主）：true=已处理（骨架 ACK）；false=不 ACK 留待重投。 */
    public interface RecordHandler {
        boolean process(MapRecord<String, Object, Object> record);
    }

    private final StreamOperations<String, Object, Object> streamOps;

    /** 建组一次性标志（键=streamKey|group；两步验证确认后宿主轮询不再发 XGROUP CREATE） */
    private final ConcurrentHashMap<String, AtomicBoolean> groupEnsured = new ConcurrentHashMap<>();

    public StreamConsumerSkeleton(StreamOperations<String, Object, Object> streamOps) {
        this.streamOps = streamOps;
    }

    /** 消费一轮：两步建组→read(Consumer.from(group, name))→逐条委托→ACK/异常不 ACK。 */
    public long consumeOnce(Spec spec, RecordHandler handler) {
        ensureGroup(spec);
        List<MapRecord<String, Object, Object>> records = streamOps.read(
                Consumer.from(spec.group(), spec.consumerName()),
                StreamOffset.create(spec.streamKey(), ReadOffset.lastConsumed()));
        if (records == null || records.isEmpty()) {
            return 0;
        }
        long processed = 0;
        for (MapRecord<String, Object, Object> record : records) {
            if (processSafely(spec, handler, record)) {
                processed++;
            }
        }
        return processed;
    }

    /** 空闲 PEL 回收：XPENDING 范围盘点→idle 超阈值 XCLAIM 领回→复用委托链（宕机实例遗留消息收口）。 */
    public int reclaimIdle(Spec spec, RecordHandler handler) {
        ensureGroup(spec);
        try {
            PendingMessages pending = streamOps.pending(
                    spec.streamKey(), spec.group(), Range.unbounded(), spec.reclaimBatch());
            if (pending == null) {
                return 0;
            }
            List<RecordId> idle = new ArrayList<>();
            for (PendingMessage pm : pending) {
                if (pm.getElapsedTimeSinceLastDelivery().toMillis() > spec.reclaimIdleMs()) {
                    idle.add(pm.getId());
                }
            }
            if (idle.isEmpty()) {
                return 0;
            }
            List<MapRecord<String, Object, Object>> claimed = streamOps.claim(
                    spec.streamKey(), spec.group(), spec.consumerName(),
                    Duration.ofMillis(spec.reclaimIdleMs()), idle.toArray(new RecordId[0]));
            int recovered = 0;
            if (claimed != null) {
                for (MapRecord<String, Object, Object> record : claimed) {
                    if (processSafely(spec, handler, record)) {
                        recovered++;
                    }
                }
            }
            log.debug("[StreamSkeleton] idle reclaim: candidates={}, claimed={}, recovered={}",
                    idle.size(), claimed == null ? 0 : claimed.size(), recovered);
            return recovered;
        } catch (Exception e) {
            log.debug("[StreamSkeleton] idle reclaim skipped: {}", e.getMessage());
            return 0;
        }
    }

    /** 单条编排：委托异常不 ACK 留待重投（返回 true=已处理并 ACK）。 */
    private boolean processSafely(Spec spec, RecordHandler handler, MapRecord<String, Object, Object> record) {
        boolean handled;
        try {
            handled = handler.process(record);
        } catch (Exception e) {
            log.debug("[StreamSkeleton] handler failed, no ack (redelivery): record={}, err={}",
                    record.getId(), e.getMessage());
            return false; // 异常不 ACK 留待重投
        }
        if (handled) {
            streamOps.acknowledge(spec.streamKey(), spec.group(), record.getId());
        }
        return handled;
    }

    /** 幂等建组（两步验证：createGroup 异常经 XINFO GROUPS 核组存在性，存在=置位，
     * 不存在=留下轮重试；BUSYGROUP 字面匹配脆弱面退役）。 */
    public void ensureGroup(Spec spec) {
        String flagKey = spec.streamKey() + "|" + spec.group();
        AtomicBoolean flag = groupEnsured.computeIfAbsent(flagKey, k -> new AtomicBoolean(false));
        if (flag.get()) {
            return;
        }
        try {
            streamOps.createGroup(spec.streamKey(), ReadOffset.from("0"), spec.group());
            flag.set(true);
        } catch (Exception e) {
            if (groupExists(spec.streamKey(), spec.group())) {
                log.debug("[StreamSkeleton] group create exception but group exists (BUSYGROUP semantics): {}",
                        e.getMessage());
                flag.set(true);
            } else {
                log.debug("[StreamSkeleton] group create failed and group absent, retry next round: {}",
                        e.getMessage());
            }
        }
    }

    /** XINFO GROUPS 组存在性验证（查询失败视为不存在留重试）。 */
    private boolean groupExists(String streamKey, String group) {
        try {
            for (StreamInfo.XInfoGroup candidate : streamOps.groups(streamKey)) {
                if (group.equals(candidate.groupName())) {
                    return true;
                }
            }
        } catch (Exception e) {
            return false;
        }
        return false;
    }
}
