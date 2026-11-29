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

    private final KnowledgeClient knowledgeClient;

    private final int timeoutSeconds;

    private final java.util.concurrent.ExecutorService pool =
            AgenticExecutors.createVirtual("structquery-shadow");

    private final AtomicLong shadowTotal = new AtomicLong();

    private final AtomicLong shadowFallbackTotal = new AtomicLong();

    /** CV 审计修复（P0 启动阻断）：本类有两个构造器，Spring 无 @Autowired 标记时无法择一
     *  （"No default constructor found"）——生产装配走本构造器；双参形态=测试直构面。 */
    @org.springframework.beans.factory.annotation.Autowired
    public StructQueryIntentService(KnowledgeClient knowledgeClient) {
        this(knowledgeClient, 5);
    }

    StructQueryIntentService(KnowledgeClient knowledgeClient, int timeoutSeconds) {
        this.knowledgeClient = knowledgeClient;
        this.timeoutSeconds = timeoutSeconds;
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
        Mode m = mode();
        if (m == Mode.OFF) {
            return null; // off=零调用零日志（四态之首）
        }
        long t0 = System.currentTimeMillis();
        Map<String, Object> body = new HashMap<>();
        body.put("question", question == null ? "" : question);
        body.put("hints", hints == null ? Map.of() : hints);
        body.put("userId", "shadow");
        body.put("requestId", "shadow-" + Long.toHexString(System.currentTimeMillis()));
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
            log.warn("[StructQueryShadow] translated=TIMEOUT fallback=service-timeout-{}s", timeoutSeconds);
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            f.cancel(true);
            shadowFallbackTotal.incrementAndGet();
            recordTrace("ERROR", null, t0);
            return null;
        } catch (ExecutionException e) {
            shadowFallbackTotal.incrementAndGet();
            recordTrace("ERROR", null, t0);
            log.warn("[StructQueryShadow] translated=ERROR error={}",
                    String.valueOf(e.getCause() == null ? e.getMessage() : e.getCause().getMessage()));
            return null;
        }
        // R.fail 降级体=显式失败面（fallback 工厂 50301）→ 同 fallback 计数
        if (answer == null || answer.get("status") == null) {
            shadowFallbackTotal.incrementAndGet();
            recordTrace("FALLBACK", null, t0);
            log.warn("[StructQueryShadow] translated=FALLBACK (unavailable/fail body)");
            return null;
        }
        String status = String.valueOf(answer.get("status"));
        Set<String> ids = extractIds(answer.get("rows"));
        long overlap = existingIds == null ? 0
                : ids.stream().filter(existingIds::contains).count();
        long union = existingIds == null ? ids.size()
                : existingIds.size() + ids.size() - overlap;
        shadowTotal.incrementAndGet();
        recordTrace(status, String.valueOf(answer.get("entity")), t0);
        log.info("[StructQueryShadow] translated={} idsOverlap={}/{} rows={} mode=shadow costMs={}",
                status, overlap, union, ids.size(), System.currentTimeMillis() - t0);
        return answer; // shadow=不改答案（返回值仅供测试断言）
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

    /**
     * CV-C9b：形态分派入口（off/shadow=shadow 面；enforce=enforce 面——OK 列表=候选替换
     * 载体、OK 聚合=事实段+routeHint=DIRECT；非 OK/fail 体/异常=fallback 计数+null=回退
     * 既有 PreciseConstraintParser 链〔对运维可见：日志+计数〕）。
     */
    public Map<String, Object> probe(String question, Map<String, Object> hints,
                                     java.util.Collection<String> existingIds) {
        return mode() == Mode.ENFORCE
                ? enforceProbe(question, hints, existingIds)
                : shadowProbe(question, hints, existingIds);
    }

    /** enforce 探针（C9b 面；返回 null=回退既有链）。 */
    public Map<String, Object> enforceProbe(String question, Map<String, Object> hints,
                                            java.util.Collection<String> existingIds) {
        long t0 = System.currentTimeMillis();
        Map<String, Object> body = new HashMap<>();
        body.put("question", question == null ? "" : question);
        body.put("hints", hints == null ? Map.of() : hints);
        body.put("userId", "structquery");
        body.put("requestId", "sq-" + Long.toHexString(System.currentTimeMillis()));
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
            log.warn("[StructQueryFallback] enforce translated=TIMEOUT -> 回退既有约束链（fallback 可见面）");
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            f.cancel(true);
            shadowFallbackTotal.incrementAndGet();
            recordTrace("ERROR", null, t0);
            return null;
        } catch (ExecutionException e) {
            shadowFallbackTotal.incrementAndGet();
            recordTrace("ERROR", null, t0);
            log.warn("[StructQueryFallback] enforce translated=ERROR -> 回退既有约束链: {}",
                    String.valueOf(e.getCause() == null ? e.getMessage() : e.getCause().getMessage()));
            return null;
        }
        if (answer == null || answer.get("status") == null) {
            shadowFallbackTotal.incrementAndGet();
            recordTrace("FALLBACK", null, t0);
            log.warn("[StructQueryFallback] enforce translated=FALLBACK -> 回退既有约束链");
            return null;
        }
        String status = String.valueOf(answer.get("status"));
        if (!"OK".equals(status)) {
            shadowFallbackTotal.incrementAndGet();
            recordTrace(status, String.valueOf(answer.get("entity")), t0);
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
            return answer;
        }
        log.info("[StructQueryEnforce] OK list rows={} -> 候选替换（跳过 rag/search 约束调用）costMs={}",
                extractIds(answer.get("rows")).size(), System.currentTimeMillis() - t0);
        return answer;
    }
}