package com.agentic.framework.structquery.exec;

import com.agentic.framework.core.guard.RateLimiter;
import com.agentic.framework.structquery.compile.SpecCompiler;
import com.agentic.framework.structquery.model.StructQueryResult;
import com.agentic.framework.structquery.model.StructQuerySpec;
import com.agentic.framework.structquery.schema.SchemaCatalog;
import com.agentic.framework.structquery.validate.SpecValidator;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * CN-D6：查询执行器（validator→supports 择优〔多支持按编译器列表顺序取末位=InMemory&lt;SQL
 * 优先级面，D9 供给〕→执行〔超时 queryTimeoutMs+行帽 maxRows〕→QueryAuditPort 审计
 * 〔业务适配写 t_agent_trace traceType=structquery〕+core RateLimiter 按面独立桶）。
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

    /** CO-E2：查询执行池（AgenticExecutors 注册表可观测+ExecutorRegistryLifecycle @PreDestroy 全局停机；
     *  原每 query newSingleThreadExecutor+finally shutdown=建池/销毁 churn 消灭）。 */
    private final java.util.concurrent.ExecutorService queryPool =
            com.agentic.framework.core.exec.AgenticExecutors.createVirtual("structquery-exec");

    private final RateLimiter rateLimiter;

    private final InMemoryExecFn inMemoryFn;

    private final SqlExecFn sqlFn;

    public QueryExecutor(SpecValidator validator, List<SpecCompiler> compilers,
                         QueryAuditPort auditPort, RateLimiter rateLimiter,
                         InMemoryExecFn inMemoryFn, SqlExecFn sqlFn) {
        this.validator = validator;
        this.compilers = compilers;
        this.auditPort = auditPort;
        this.rateLimiter = rateLimiter;
        this.inMemoryFn = inMemoryFn;
        this.sqlFn = sqlFn;
    }

    /**
     * 执行入口（校验拒绝抛 {@link DefaultSpecValidator.SpecRejectException}；限流/
     * 无编译器/超时抛 {@link RejectException}——reason 供调用方 WARN 面）。
     */
    public StructQueryResult execute(SchemaCatalog catalog, StructQuerySpec spec,
                                     String rateKey) throws Exception {
        // ①校验（D5b 8 类拒绝）
        validator.validate(spec);
        // ②限流（core RateLimiter 按面独立桶）
        if (rateLimiter != null && !rateLimiter.tryAcquire(rateKey)) {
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
            throw new RejectException("no_compiler", "无支持该规格的编译器");
        }
        long t0 = System.currentTimeMillis();
        var compiled = chosen.compile(catalog, spec);
        // ④执行（超时 queryTimeoutMs+行帽 maxRows；溢出行数=unknownCount）
        long timeoutMs = catalog.queryTimeoutMs();
        int maxRows = catalog.maxRows();
        ExecutorService single = queryPool; // CO-E2：字段化池（churn 消灭）
        List<StructQueryResult.Row> all;
        // CO-E2：原外层 try{...}finally{single.shutdown()} 拆除——池=注册表托管字段
        // （ExecutorRegistryLifecycle @PreDestroy 全局停机）；内层 try-catch 超时/执行语义逐字保留。
        {
            Callable<List<StructQueryResult.Row>> task = compiled.inMemoryFace()
                    ? () -> (inMemoryFn == null
                            ? List.<StructQueryResult.Row>of()
                            : inMemoryFn.exec(spec, catalog))
                    : () -> (sqlFn == null
                            ? List.<StructQueryResult.Row>of()
                            : sqlFn.exec(compiled.sql(), compiled.bindings()));
            Future<List<StructQueryResult.Row>> f = single.submit(task);
            try {
                all = f.get(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException te) {
                f.cancel(true);
                long cost = System.currentTimeMillis() - t0;
                auditSafely(spec, StructQueryResult.timeoutFace(), cost);
                throw new RejectException("timeout", "structquery 查询超时（" + timeoutMs + "ms）");
            } catch (ExecutionException ee) {
                Throwable cause = ee.getCause() == null ? ee : ee.getCause();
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
        auditSafely(spec, result, costMs);
        return result;
    }

    private void auditSafely(StructQuerySpec spec, StructQueryResult result, long costMs) {
        if (auditPort == null) {
            return;
        }
        try {
            auditPort.audit(spec, result, costMs);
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
