package com.agentic.framework.structquery.exec;

import com.agentic.framework.structquery.compile.SpecCompiler;
import com.agentic.framework.structquery.model.StructQueryResult;
import com.agentic.framework.structquery.model.StructQuerySpec;
import com.agentic.framework.structquery.schema.SchemaCatalog;
import com.agentic.framework.structquery.validate.SpecValidator;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;

/**
 * CN-D6：查询执行器（validator→supports 择优〔多支持按编译器列表顺序取末位=InMemory&lt;SQL
 * 优先级面，D9 供给〕→执行〔超时 queryTimeoutMs+行帽 maxRows〕→QueryAuditPort 审计
 * 〔业务适配写宿主 trace 表 traceType=structquery〕+core RateLimiter 按面独立桶）。
 *
 * <p>执行面抽象：内存编译器产物（CompiledQuery.inMemoryFace）走 {@code inMemoryFn}（D7
 * InMemoryCompiler 自含过滤逻辑）；SQL 产物走 {@code sqlFn}（D8/D9 只读源 JdbcTemplate
 * 面）。行帽截断后溢出行数记入 unknownCount（审计三计数之一；before/after 过滤计数
 * =D9 SQL 面语义，框架面占位同值）。</p>
 */
public class QueryExecutor {

    /** SQL 面执行函数（D8/D9 只读源 JdbcTemplate 供给）。 */
    public interface SqlExecFn {

        List<StructQueryResult.Row> exec(String sql, List<Object> bindings) throws Exception;
    }

    /** 内存面执行函数（D7 InMemoryCompiler 自含过滤面供给）。 */
    public interface InMemoryExecFn {

        List<StructQueryResult.Row> exec(StructQuerySpec spec, SchemaCatalog catalog) throws Exception;
    }

    private final SpecValidator validator;

    private final List<SpecCompiler> compilers;

    private final QueryAuditPort auditPort;

    /** CO-E2/CV-C10（op1）：查询执行池构造注入（装配方提供 AgenticExecutors.createVirtual
     *  形态池——spring 模块 @Bean 面/宿主覆写；core 解耦后本模块零 core import）。 */
    private final ExecutorService queryPool;

    /** CV-C10（op1）：限流准入函数（null=不限流；装配方适配 core RateLimiter::tryAcquire
     *  per-key 桶=按 rateKey 独立桶语义随迁）。 */
    private final Predicate<String> ratePermit;

    private final InMemoryExecFn inMemoryFn;

    private final SqlExecFn sqlFn;

    public QueryExecutor(SpecValidator validator, List<SpecCompiler> compilers,
                         QueryAuditPort auditPort, ExecutorService queryPool,
                         Predicate<String> ratePermit,
                         InMemoryExecFn inMemoryFn, SqlExecFn sqlFn) {
        this.validator = validator;
        this.compilers = compilers;
        this.auditPort = auditPort;
        this.queryPool = queryPool;
        this.ratePermit = ratePermit;
        this.inMemoryFn = inMemoryFn;
        this.sqlFn = sqlFn;
    }

    /**
     * 执行入口（校验拒绝抛 {@link DefaultSpecValidator.SpecRejectException}；限流/
     * 无编译器/执行函数缺位/超时抛 {@link RejectException}——reason 供调用方 WARN 面）。
     * CV-C5（op2）：七路径审计全覆盖（REJECTED/RATE_LIMITED/NO_COMPILER/EXECUTOR_MISSING/
     * TIMEOUT/EXEC_ERROR/SUCCESS——原仅成功/超时两面退役）。
     */
    public StructQueryResult execute(SchemaCatalog catalog, StructQuerySpec spec,
                                     String rateKey) throws Exception {
        // ①校验（D5b 8 类+CV-C4a v2 面）——拒绝路径审计
        try {
            validator.validate(spec);
        } catch (com.agentic.framework.structquery.validate.DefaultSpecValidator.SpecRejectException e) {
            auditSafely(record("REJECTED", spec, null, null, 0L, 0, 0, 0, e.reason));
            throw e;
        }
        // ②限流（ratePermit 装配面=core RateLimiter::tryAcquire 适配，按 key 独立桶；
        // rateKey 形态=structquery:<entity>:<主体>，CV-C5 op3 调用方契约）
        if (ratePermit != null && !ratePermit.test(rateKey)) {
            auditSafely(record("RATE_LIMITED", spec, null, null, 0L, 0, 0, 0, "rate_limited"));
            throw new RejectException("rate_limited", "structquery 查询限流（按面独立桶）");
        }
        // ③编译器择优：supports 命中者取列表末位（InMemory<SQL 优先级面）
        SpecCompiler chosen = null;
        for (SpecCompiler c : compilers) {
            if (c.supports(catalog, spec)) {
                chosen = c;
            }
        }
        if (chosen == null) {
            auditSafely(record("NO_COMPILER", spec, null, null, 0L, 0, 0, 0, "no_compiler"));
            throw new RejectException("no_compiler", "无支持该规格的编译器");
        }
        long t0 = System.currentTimeMillis();
        var compiled = chosen.compile(catalog, spec);
        // CV-C5（op2）：执行函数缺位=静默空集退役（fail-closed RejectException+审计）
        if (compiled.inMemoryFace() && inMemoryFn == null) {
            auditSafely(record("EXECUTOR_MISSING", spec, null, null, 0L, 0, 0, 0,
                    "executor_missing:inMemoryFn"));
            throw new RejectException("executor_missing", "inMemoryFn 缺位（静默空集退役=fail-closed）");
        }
        if (!compiled.inMemoryFace() && sqlFn == null) {
            auditSafely(record("EXECUTOR_MISSING", spec, null, null, 0L, 0, 0, 0,
                    "executor_missing:sqlFn"));
            throw new RejectException("executor_missing", "sqlFn 缺位（静默空集退役=fail-closed）");
        }
        // ④执行（超时 queryTimeoutMs+行帽 maxRows；溢出行数=unknownCount）
        long timeoutMs = catalog.queryTimeoutMs();
        int maxRows = catalog.maxRows();
        ExecutorService single = queryPool; // CO-E2：字段化池（churn 消灭）
        List<StructQueryResult.Row> all;
        // CO-E2：原外层 try{...}finally{single.shutdown()} 拆除——池=注册表托管字段
        // （ExecutorRegistryLifecycle @PreDestroy 全局停机）；内层 try-catch 超时/执行语义保留+
        // CV-C5：TIMEOUT/EXEC_ERROR 双路径审计补齐。
        {
            Callable<List<StructQueryResult.Row>> task = compiled.inMemoryFace()
                    ? () -> inMemoryFn.exec(spec, catalog)
                    : () -> sqlFn.exec(compiled.sql(), compiled.bindings());
            Future<List<StructQueryResult.Row>> f = single.submit(task);
            try {
                all = f.get(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException te) {
                f.cancel(true);
                long cost = System.currentTimeMillis() - t0;
                auditSafely(record("TIMEOUT", spec, compiled.inMemoryFace() ? null : compiled.sql(),
                        compiled.inMemoryFace() ? null : compiled.bindings(), cost, 0, 0, 0, "timeout"));
                throw new RejectException("timeout", "structquery 查询超时（" + timeoutMs + "ms）");
            } catch (ExecutionException ee) {
                long cost = System.currentTimeMillis() - t0;
                Throwable cause = ee.getCause() == null ? ee : ee.getCause();
                auditSafely(record("EXEC_ERROR", spec,
                        compiled.inMemoryFace() ? null : compiled.sql(),
                        compiled.inMemoryFace() ? null : compiled.bindings(), cost, 0, 0, 0,
                        cause.getClass().getSimpleName() + ":" + String.valueOf(cause.getMessage())));
                if (cause instanceof Exception e) {
                    throw e;
                }
                throw ee;
            }
        }
        long costMs = System.currentTimeMillis() - t0;
        int unknown = Math.max(0, all.size() - maxRows);
        List<StructQueryResult.Row> rows = all.size() > maxRows ? all.subList(0, maxRows) : all;
        var result = new StructQueryResult(rows, all.size(), rows.size(), unknown,
                chosen.getClass().getSimpleName());
        auditSafely(record("SUCCESS", spec, compiled.inMemoryFace() ? null : compiled.sql(),
                compiled.inMemoryFace() ? null : compiled.bindings(), costMs,
                all.size(), rows.size(), unknown, null));
        return result;
    }

    /** CV-C5（op2）：全路径审计记录组装（entity/userId/requestId=调用方上下文面 null 透传——
     *  单实体面由业务适配提供宿主主实体名；sql/bindings 仅 SQL 面携带）。 */
    private QueryAuditRecord record(String status, StructQuerySpec spec, String sql,
                                    List<Object> bindings, long costMs, Integer before, Integer after,
                                    Integer unknown, String rejectReason) {
        return new QueryAuditRecord(status, null, QueryAuditRecord.summarize(spec), sql, bindings,
                costMs, before, after, unknown, rejectReason, null, null);
    }

    private void auditSafely(QueryAuditRecord r) {
        if (auditPort == null) {
            return;
        }
        try {
            auditPort.audit(r);
        } catch (Exception e) {
            // 审计失败不阻断查询结果（best-effort，M8-9 同族口径）
        }
    }

    /** 执行期拒绝（限流/无编译器/超时——reason 供调用方 WARN）。 */
    public static class RejectException extends RuntimeException {

        public final String reason;

        public RejectException(String reason, String message) {
            super(message);
            this.reason = reason;
        }
    }
}
