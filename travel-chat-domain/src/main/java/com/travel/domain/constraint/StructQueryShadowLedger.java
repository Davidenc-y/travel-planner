package com.travel.domain.constraint;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * CX-C8：结构化查询 shadow 日账本——Redis 日分片 hash {@code {ns}:structquery:shadow:{yyyyMMdd}}。
 * 字段 {@code kind.total / ok / fallback / overlapSum / unionSum / costSum}，kind 取 shadow 四类
 * （AGGREGATE / ORDERED_LIST / COMPLETE_LIST / TRUNCATED_LIST）、取数失败的 UNAVAILABLE、enforce 探针的 ENFORCE；
 * {@code ALL.*} 汇总 shadow 面全部探针（不含 ENFORCE）。HINCRBY 累加，写入即续期 8 天。
 * 开关 {@code travel.structquery.shadow.ledger-enabled}（默认 true；false=零写零读）。
 *
 * <p>审计修正（2026-12-06）：原实现的 record() 全仓零调用方、overlap/union/cost 入参被忽略、
 * 开关只存在于注释、"week" 是 6 天前单日快照。现在由 StructQueryIntentService 的两个探针真实写入，
 * 端点读区间逐日求和的视图。</p>
 */
@Slf4j
@Component
public class StructQueryShadowLedger {

    static final DateTimeFormatter DAY_FMT = DateTimeFormatter.ofPattern("yyyyMMdd");
    static final Duration TTL = Duration.ofDays(8);
    /** shadow 四类（与 StructQueryGate.Kind 同名）。 */
    static final List<String> KINDS = List.of("AGGREGATE", "ORDERED_LIST", "COMPLETE_LIST", "TRUNCATED_LIST");
    /** 取数失败（超时/异常/无应答体）——归不到具体 kind 的探针。 */
    static final String UNAVAILABLE = "UNAVAILABLE";
    /** enforce 探针。 */
    static final String ENFORCE = "ENFORCE";
    /** shadow 面汇总。 */
    static final String ALL = "ALL";
    static final List<String> METRICS = List.of("total", "ok", "fallback", "overlapSum", "unionSum", "costSum");

    private final StringRedisTemplate redis;
    private final String keyPrefix;
    private final boolean enabled;

    /** 直构测试用（redis=null → 零写零读）。 */
    public StructQueryShadowLedger() {
        this(null, "", true);
    }

    @Autowired
    public StructQueryShadowLedger(StringRedisTemplate redis, com.agentic.framework.core.AgenticNamespace ns,
                                   @Value("${travel.structquery.shadow.ledger-enabled:true}") boolean enabled) {
        this(redis, ns.prefix() + "structquery:shadow:", enabled);
    }

    /** 直构测试用（带前缀与开关）。 */
    public StructQueryShadowLedger(StringRedisTemplate redis, String keyPrefix, boolean enabled) {
        this.redis = redis;
        this.keyPrefix = keyPrefix == null ? "" : keyPrefix;
        this.enabled = enabled;
    }

    /** 记一次探针结果：status=OK 记 ok，其余记 fallback；失败吞并 WARN，不影响主链。 */
    public void record(String kind, String status, long overlap, long union, long costMs) {
        if (redis == null || !enabled || kind == null || kind.isBlank()) {
            return;
        }
        try {
            String dayKey = keyPrefix + LocalDate.now().format(DAY_FMT);
            boolean ok = "OK".equalsIgnoreCase(status);
            long[] delta = {1L, ok ? 1L : 0L, ok ? 0L : 1L, Math.max(0L, overlap), Math.max(0L, union), Math.max(0L, costMs)};
            incr(dayKey, kind, delta);
            if (!ENFORCE.equals(kind)) {
                incr(dayKey, ALL, delta);
            }
            redis.expire(dayKey, TTL);
        } catch (Exception e) {
            log.warn("[StructQueryShadow] ledger 写入失败（审计面，不影响主链）: {}", e.getMessage());
        }
    }

    private void incr(String dayKey, String kind, long[] delta) {
        var hash = redis.opsForHash();
        for (int i = 0; i < METRICS.size(); i++) {
            if (delta[i] != 0L) {
                hash.increment(dayKey, kind + "." + METRICS.get(i), delta[i]);
            }
        }
    }

    /**
     * 区间视图（[from, to] 逐日求和）：各 kind 与 ALL、ENFORCE 的
     * {@code total / ok / fallback / okRate / overlapRate / avgCostMs}；比率为 "0.xxxx" 字符串，无样本="N/A"。
     */
    public Map<String, Object> view(LocalDate from, LocalDate to) {
        Map<String, Map<String, Long>> sum = new LinkedHashMap<>();
        List<String> kinds = new ArrayList<>(KINDS);
        kinds.add(UNAVAILABLE);
        kinds.add(ALL);
        kinds.add(ENFORCE);
        for (String k : kinds) {
            sum.put(k, new HashMap<>());
        }
        if (redis != null && enabled && from != null && to != null && !to.isBefore(from)) {
            try {
                for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
                    Map<Object, Object> raw = redis.opsForHash().entries(keyPrefix + d.format(DAY_FMT));
                    if (raw == null || raw.isEmpty()) {
                        continue;
                    }
                    for (String k : kinds) {
                        for (String m : METRICS) {
                            Object v = raw.get(k + "." + m);
                            if (v != null) {
                                sum.get(k).merge(m, Long.parseLong(String.valueOf(v)), Long::sum);
                            }
                        }
                    }
                }
            } catch (Exception e) {
                log.warn("[StructQueryShadow] ledger 读取失败（返回已聚合部分）: {}", e.getMessage());
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        sum.forEach((k, m) -> out.put(k, render(m)));
        return out;
    }

    static Map<String, Object> render(Map<String, Long> m) {
        long total = m.getOrDefault("total", 0L);
        long ok = m.getOrDefault("ok", 0L);
        long fallback = m.getOrDefault("fallback", 0L);
        long overlapSum = m.getOrDefault("overlapSum", 0L);
        long unionSum = m.getOrDefault("unionSum", 0L);
        long costSum = m.getOrDefault("costSum", 0L);
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("total", total);
        v.put("ok", ok);
        v.put("fallback", fallback);
        v.put("okRate", total > 0 ? String.format("%.4f", (double) ok / total) : "N/A");
        v.put("overlapRate", unionSum > 0 ? String.format("%.4f", (double) overlapSum / unionSum) : "N/A");
        v.put("avgCostMs", total > 0 ? costSum / total : 0L);
        return v;
    }
}
