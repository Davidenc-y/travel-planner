package com.travel.domain.constraint;

import com.agentic.framework.core.exec.AgenticExecutors;
import com.agentic.framework.trace.core.TraceContext;
import com.travel.domain.client.KnowledgeClient;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * CV-C9a（op2）：结构化查询意图服务（shadow 面）。mode=off|shadow|enforce（键
 * {@code travel.structquery.nl.mode} 缺省 off；enforce=C9b 另拍）。shadow=调用+
 * 一行观测日志+计数器+trace 摘要列，**不改答案**（返回值仅供测试断言）；5s 硬超时
 * （service 层 Future 面——Feign Options=client 级全局 2s/12s，方法级 5s 无法原生
 * 表达，偏差披露）；任何非 OK/超时/异常=fallback 计数（E-17 反例面=运维可见）。
 * trace 摘要列（TraceDraft.structQueryShadow）=status/entity/mode/costMs——
 * **禁问句原文与谓词值原文**（E-170/CV-C9 op3 同律）。
 */
@Slf4j
@Component
public class StructQueryIntentService {

    /** 引擎形态（C7 的 agentic.structquery.nl.mode=装配形态，本键=意图接入形态）。 */
    @Value("${travel.structquery.nl.mode:off}")
    private String mode;

    /** CW-F1（#135）：enforce 回退后是否再打 shadowProbe（false=修复态不二次 NL；true=旧行为回退）。 */
    @Value("${travel.structquery.shadow-after-fallback:false}")
    private boolean shadowAfterFallback;

    private final KnowledgeClient knowledgeClient;

    private final int timeoutSeconds;

    private final java.util.concurrent.ExecutorService pool =
            AgenticExecutors.createVirtual("structquery-shadow");

    private final AtomicLong shadowTotal = new AtomicLong();

    private final AtomicLong shadowFallbackTotal = new AtomicLong();

    /** CX-C8：shadow 日账本（optional：直构/受限上下文缺位=只走进程内计数）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private StructQueryShadowLedger ledger;

    /** CW-F1（#147）：探针超时配置化（默认 5s；单构造器消除双构造器歧义）。 */
    @org.springframework.beans.factory.annotation.Autowired
    public StructQueryIntentService(KnowledgeClient knowledgeClient,
                                    @Value("${travel.structquery.probe.timeout-seconds:5}") int timeoutSeconds) {
        this.knowledgeClient = knowledgeClient;
        this.timeoutSeconds = timeoutSeconds;
    }

    int timeoutSeconds() {
        return timeoutSeconds;
    }

    /** 引擎形态（枚举容错：非法值=OFF 诚实缺省）。 */
    public Mode mode() {
        try {
            return Mode.valueOf(mode == null ? "OFF" : mode.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return Mode.OFF;
        }
    }

    public enum Mode { OFF, SHADOW, ENFORCE }

    /**
     * shadow 探针（C9a 面；enforce 探针=C9b）。existingIds=既有约束链候选 docId 集。
     *
     * @return 应答 Map（off/失败=null——调用方零消费面）
     */
    public Map<String, Object> shadowProbe(String question, Map<String, Object> hints,
                                           java.util.Collection<String> existingIds) {
        return shadowProbe(question, hints, existingIds, "shadow",
                "shadow-" + Long.toHexString(System.currentTimeMillis()));
    }

    /** CW-C1：shadow 探针（透传真实 userId/requestId）。 */
    public Map<String, Object> shadowProbe(String question, Map<String, Object> hints,
                                           java.util.Collection<String> existingIds,
                                           String userId, String requestId) {
        Mode m = mode();
        if (m != Mode.SHADOW && !(shadowAfterFallback && m == Mode.ENFORCE)) {
            return null; // CW-F1：仅 SHADOW 执行；ENFORCE 回退后默认不再二次 NL
        }
        long t0 = System.currentTimeMillis();
        Map<String, Object> body = new HashMap<>();
        body.put("question", question == null ? "" : question);
        body.put("hints", hints == null ? Map.of() : hints);
        body.put("userId", userId == null || userId.isBlank() ? "shadow" : userId);
        body.put("requestId", requestId == null || requestId.isBlank()
                ? "shadow-" + Long.toHexString(System.currentTimeMillis()) : requestId);
        Future<Map<String, Object>> f = pool.submit(() -> {
            com.travel.common.result.R<Map<String, Object>> resp = knowledgeClient.structQueryQuery(body);
            return resp != null && resp.getData() != null ? resp.getData() : null;
        });
        Map<String, Object> answer;
        try {
            answer = f.get(timeoutSeconds, TimeUnit.SECONDS);
        } catch (TimeoutException te) {
            f.cancel(true);
            shadowFallbackTotal.incrementAndGet();
            recordTrace("TIMEOUT", null, t0);
            ledgerRecord(StructQueryShadowLedger.UNAVAILABLE, "TIMEOUT", 0, 0, t0);
            log.warn("[StructQueryShadow] translated=TIMEOUT fallback=service-timeout-{}s", timeoutSeconds);
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            f.cancel(true);
            shadowFallbackTotal.incrementAndGet();
            recordTrace("ERROR", null, t0);
            ledgerRecord(StructQueryShadowLedger.UNAVAILABLE, "ERROR", 0, 0, t0);
            return null;
        } catch (ExecutionException e) {
            shadowFallbackTotal.incrementAndGet();
            recordTrace("ERROR", null, t0);
            ledgerRecord(StructQueryShadowLedger.UNAVAILABLE, "ERROR", 0, 0, t0);
            log.warn("[StructQueryShadow] translated=ERROR error={}",
                    String.valueOf(e.getCause() == null ? e.getMessage() : e.getCause().getMessage()));
            return null;
        }
        // R.fail 降级体=显式失败面（fallback 工厂 50301）→ 同 fallback 计数
        if (answer == null || answer.get("status") == null) {
            shadowFallbackTotal.incrementAndGet();
            recordTrace("FALLBACK", null, t0);
            ledgerRecord(StructQueryShadowLedger.UNAVAILABLE, "FALLBACK", 0, 0, t0);
            log.warn("[StructQueryShadow] translated=FALLBACK (unavailable/fail body)");
            return null;
        }
        String status = String.valueOf(answer.get("status"));
        String kind = classifyShadowKind(answer);
        shadowByKind.computeIfAbsent(kind, k -> new AtomicLong()).incrementAndGet();
        Set<String> ids = extractIds(answer.get("rows"));
        long overlap = existingIds == null ? 0
                : ids.stream().filter(existingIds::contains).count();
        long union = existingIds == null ? ids.size()
                : existingIds.size() + ids.size() - overlap;
        shadowTotal.incrementAndGet();
        recordTrace(status, String.valueOf(answer.get("entity")), t0);
        ledgerRecord(kind, status, overlap, union, t0);   // CX-C8：kind 已分类、重叠已算
        log.info("[StructQueryShadow] kind={} translated={} idsOverlap={}/{} rows={} mode=shadow costMs={}",
                kind, status, overlap, union, ids.size(), System.currentTimeMillis() - t0);
        return answer; // shadow=不改答案（返回值仅供测试断言）
    }

    /** CX-C8：账本写入（失败吞并，不影响主链）。 */
    void ledgerRecord(String kind, String status, long overlap, long union, long t0) {
        if (ledger == null) {
            return;
        }
        try {
            ledger.record(kind, status, overlap, union, System.currentTimeMillis() - t0);
        } catch (Exception e) {
            log.warn("[StructQueryShadow] ledger 写入异常（不影响主链）: {}", e.getMessage());
        }
    }

    /** CW-C5b：shadow 分 kind 计数（AGGREGATE / ORDERED_LIST / COMPLETE_LIST / TRUNCATED_LIST）。 */
    private final java.util.concurrent.ConcurrentHashMap<String, AtomicLong> shadowByKind =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** CX-C7：kind 分类包级单源（settle 消费面）。 */
    static StructQueryGate.Kind classifyKind(java.util.Map<String, Object> answer) {
        Object agg = answer.get("aggregate");
        if (agg instanceof List<?> list && !list.isEmpty()) {
            return StructQueryGate.Kind.AGGREGATE;
        }
        if (java.lang.Boolean.TRUE.equals(answer.get("truncated"))) {
            return StructQueryGate.Kind.TRUNCATED_LIST;
        }
        if (answer.get("ordering") != null && !String.valueOf(answer.get("ordering")).isBlank()) {
            return StructQueryGate.Kind.ORDERED_LIST;
        }
        return StructQueryGate.Kind.COMPLETE_LIST;
    }

    static String classifyShadowKind(java.util.Map<String, Object> answer) {
        return classifyKind(answer).name();   // CX-C7：委托 classifyKind 单源
    }

    public long shadowCountForKind(String kind) {
        AtomicLong c = shadowByKind.get(kind);
        return c == null ? 0L : c.get();
    }

    /** shadow 观测计数（运维可见面；registry 指标挂接归审计段实弹）。 */
    public long shadowTotal() {
        return shadowTotal.get();
    }

    public long shadowFallbackTotal() {
        return shadowFallbackTotal.get();
    }

    @SuppressWarnings("unchecked")
    private static Set<String> extractIds(Object rows) {
        Set<String> ids = new HashSet<>();
        if (rows instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> row && row.get("id") != null) {
                    ids.add(String.valueOf(row.get("id")));
                }
            }
        }
        return ids;
    }

    private static void recordTrace(String status, String entity, long t0) {
        if (!TraceContext.active()) {
            return;
        }
        TraceContext.current().trace.setStructQueryShadow(
                "status=" + status + ";entity=" + entity + ";mode=shadow;costMs="
                        + (System.currentTimeMillis() - t0));
    }

    /** enforce 探针（C9b 面；返回 null=回退既有链）。 */
    public Map<String, Object> enforceProbe(String question, Map<String, Object> hints,
                                            java.util.Collection<String> existingIds) {
        return enforceProbe(question, hints, existingIds, "structquery",
                "sq-" + Long.toHexString(System.currentTimeMillis()));
    }

    /** CW-C1：enforce 探针（透传真实 userId/requestId）。 */
    public Map<String, Object> enforceProbe(String question, Map<String, Object> hints,
                                            java.util.Collection<String> existingIds,
                                            String userId, String requestId) {
        long t0 = System.currentTimeMillis();
        Map<String, Object> body = new HashMap<>();
        body.put("question", question == null ? "" : question);
        body.put("hints", hints == null ? Map.of() : hints);
        body.put("userId", userId == null || userId.isBlank() ? "structquery" : userId);
        body.put("requestId", requestId == null || requestId.isBlank()
                ? "sq-" + Long.toHexString(System.currentTimeMillis()) : requestId);
        Future<Map<String, Object>> f = pool.submit(() -> {
            com.travel.common.result.R<Map<String, Object>> resp = knowledgeClient.structQueryQuery(body);
            return resp != null && resp.getData() != null ? resp.getData() : null;
        });
        Map<String, Object> answer;
        try {
            answer = f.get(timeoutSeconds, TimeUnit.SECONDS);
        } catch (TimeoutException te) {
            f.cancel(true);
            shadowFallbackTotal.incrementAndGet();
            recordTrace("TIMEOUT", null, t0);
            ledgerRecord(StructQueryShadowLedger.ENFORCE, "TIMEOUT", 0, 0, t0);
            log.warn("[StructQueryFallback] enforce translated=TIMEOUT -> 回退既有约束链（fallback 可见面）");
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            f.cancel(true);
            shadowFallbackTotal.incrementAndGet();
            recordTrace("ERROR", null, t0);
            ledgerRecord(StructQueryShadowLedger.ENFORCE, "ERROR", 0, 0, t0);
            return null;
        } catch (ExecutionException e) {
            shadowFallbackTotal.incrementAndGet();
            recordTrace("ERROR", null, t0);
            ledgerRecord(StructQueryShadowLedger.ENFORCE, "ERROR", 0, 0, t0);
            log.warn("[StructQueryFallback] enforce translated=ERROR -> 回退既有约束链: {}",
                    String.valueOf(e.getCause() == null ? e.getMessage() : e.getCause().getMessage()));
            return null;
        }
        if (answer == null || answer.get("status") == null) {
            shadowFallbackTotal.incrementAndGet();
            recordTrace("FALLBACK", null, t0);
            ledgerRecord(StructQueryShadowLedger.ENFORCE, "FALLBACK", 0, 0, t0);
            log.warn("[StructQueryFallback] enforce translated=FALLBACK -> 回退既有约束链");
            return null;
        }
        String status = String.valueOf(answer.get("status"));
        if (!"OK".equals(status)) {
            shadowFallbackTotal.incrementAndGet();
            recordTrace(status, String.valueOf(answer.get("entity")), t0);
            ledgerRecord(StructQueryShadowLedger.ENFORCE, status, 0, 0, t0);
            log.warn("[StructQueryFallback] enforce translated={} -> 回退既有约束链", status);
            return null;
        }
        List<?> aggregate = answer.get("aggregate") instanceof List<?> list ? list : null;
        if (aggregate != null && !aggregate.isEmpty()) {
            if (TraceContext.active()) {
                TraceContext.current().trace.setStructQueryRouteHint("DIRECT");
            }
            log.info("[StructQueryEnforce] OK aggregate rows={} -> 事实段注入+routeHint=DIRECT costMs={}",
                    aggregate.size(), System.currentTimeMillis() - t0);
            ledgerRecord(StructQueryShadowLedger.ENFORCE, "OK", 0, 0, t0);
            return answer;
        }
        log.info("[StructQueryEnforce] OK list rows={} -> 候选替换（跳过 rag/search 约束调用）costMs={}",
                extractIds(answer.get("rows")).size(), System.currentTimeMillis() - t0);
        ledgerRecord(StructQueryShadowLedger.ENFORCE, "OK", 0, 0, t0);
        return answer;
    }
}