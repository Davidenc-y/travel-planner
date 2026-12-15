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

        List<StructQueryResult.Row> exec(SchemaCatalog catalog, String sql, List<Object> bindings) throws Exception;
    }

    /** 内存面执行函数（D7 InMemoryCompiler 自含过滤面供给）。 */
    public interface InMemoryExecFn {

        List<StructQueryResult.Row> exec(StructQuerySpec spec, SchemaCatalog catalog) throws Exception;
    }

    private final SpecValidator validator;
    /** CX-C4：按 catalog 的校验器工厂（null=沿用单校验器）。 */
    private final java.util.function.Function<SchemaCatalog, com.agentic.framework.structquery.validate.SpecValidator> validatorFactory;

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

    /** CW-C2b/C3 + CW 审计修复：计划层接线（planEnabled=false 保持旧 SpecCompiler 路径字节等价）。 */
    private final boolean planEnabled;
    private final com.agentic.framework.structquery.plan.PlanBuilder planBuilder;
    private final com.agentic.framework.structquery.plan.PlanValidator planValidator;
    private final com.agentic.framework.structquery.plan.PlanOptimizer planOptimizer;
    private final com.agentic.framework.structquery.plan.PhysicalPlanCompiler planCompiler;
    private final OperatorRegistry operatorRegistry;

    public QueryExecutor(SpecValidator validator, List<SpecCompiler> compilers,
                         QueryAuditPort auditPort, ExecutorService queryPool,
                         Predicate<String> ratePermit,
                         InMemoryExecFn inMemoryFn, SqlExecFn sqlFn) {
        this(validator, compilers, auditPort, queryPool, ratePermit, inMemoryFn, sqlFn,
                false, null, null, null, null, null);
    }

    /** CX-C4：per-catalog 工厂重载（多实体各自校验器）。 */
    public QueryExecutor(java.util.function.Function<SchemaCatalog, com.agentic.framework.structquery.validate.SpecValidator> validatorFactory,
                         List<SpecCompiler> compilers,
                         QueryAuditPort auditPort, ExecutorService queryPool,
                         Predicate<String> ratePermit,
                         InMemoryExecFn inMemoryFn, SqlExecFn sqlFn,
                         boolean planEnabled,
                         com.agentic.framework.structquery.plan.PlanBuilder planBuilder,
                         com.agentic.framework.structquery.plan.PlanValidator planValidator,
                         com.agentic.framework.structquery.plan.PlanOptimizer planOptimizer,
                         com.agentic.framework.structquery.plan.PhysicalPlanCompiler planCompiler,
                         OperatorRegistry operatorRegistry) {
        this.validator = null;
        this.validatorFactory = validatorFactory;
        this.compilers = compilers;
        this.auditPort = auditPort;
        this.queryPool = queryPool;
        this.ratePermit = ratePermit;
        this.inMemoryFn = inMemoryFn;
        this.sqlFn = sqlFn;
        this.planEnabled = planEnabled;
        this.planBuilder = planBuilder;
        this.planValidator = planValidator;
        this.planOptimizer = planOptimizer;
        this.planCompiler = planCompiler;
        this.operatorRegistry = operatorRegistry;
    }

    public QueryExecutor(SpecValidator validator, List<SpecCompiler> compilers,
                         QueryAuditPort auditPort, ExecutorService queryPool,
                         Predicate<String> ratePermit,
                         InMemoryExecFn inMemoryFn, SqlExecFn sqlFn,
                         boolean planEnabled,
                         com.agentic.framework.structquery.plan.PlanBuilder planBuilder,
                         com.agentic.framework.structquery.plan.PlanValidator planValidator,
                         com.agentic.framework.structquery.plan.PlanOptimizer planOptimizer,
                         com.agentic.framework.structquery.plan.PhysicalPlanCompiler planCompiler,
                         OperatorRegistry operatorRegistry) {
        this.validator = validator;
        this.validatorFactory = null;
        this.compilers = compilers;
        this.auditPort = auditPort;
        this.queryPool = queryPool;
        this.ratePermit = ratePermit;
        this.inMemoryFn = inMemoryFn;
        this.sqlFn = sqlFn;
        this.planEnabled = planEnabled;
        this.planBuilder = planBuilder;
        this.planValidator = planValidator;
        this.planOptimizer = planOptimizer;
        this.planCompiler = planCompiler;
        this.operatorRegistry = operatorRegistry;
    }

    /**
     * 执行入口（校验拒绝抛 {@link DefaultSpecValidator.SpecRejectException}；限流/
     * 无编译器/执行函数缺位/超时抛 {@link RejectException}——reason 供调用方 WARN 面）。
     * CV-C5（op2）：七路径审计全覆盖（REJECTED/RATE_LIMITED/NO_COMPILER/EXECUTOR_MISSING/
     * TIMEOUT/EXEC_ERROR/SUCCESS——原仅成功/超时两面退役）。
     */
    public StructQueryResult execute(SchemaCatalog catalog, StructQuerySpec spec,
                                     String rateKey) throws Exception {
        return execute(catalog, spec, new QueryContext(rateKey, catalog.entityName(), null, null));
    }

    /** CX-C4：QueryContext 重载（审计主体 + 按 catalog 校验器工厂）。 */
    public StructQueryResult execute(SchemaCatalog catalog, StructQuerySpec spec,
                                     QueryContext ctx) throws Exception {
        // CX-C4 审计修正：审计主体作为参数贯穿（原为单例可变字段，并发执行互相覆盖）
        final QueryContext qc = ctx;
        String rateKey = ctx.rateKey();
        // ①校验（D5b 8 类+CX-C4 按 catalog 工厂=多实体各自校验器；单校验器=向后兼容）
        com.agentic.framework.structquery.validate.SpecValidator effectiveValidator =
                validatorFactory != null ? validatorFactory.apply(catalog) : validator;
        try {
            effectiveValidator.validate(spec);
        } catch (com.agentic.framework.structquery.validate.DefaultSpecValidator.SpecRejectException e) {
            auditSafely(record(qc, "REJECTED", spec, null, null, 0L, 0, 0, 0, e.reason));
            throw e;
        }
        // ②限流（ratePermit 装配面=core RateLimiter::tryAcquire 适配，按 key 独立桶；
        // rateKey 形态=structquery:<entity>:<主体>，CV-C5 op3 调用方契约）
        if (ratePermit != null && !ratePermit.test(rateKey)) {
            auditSafely(record(qc, "RATE_LIMITED", spec, null, null, 0L, 0, 0, 0, "rate_limited"));
            throw new RejectException("rate_limited", "structquery 查询限流（按面独立桶）");
        }
        // CW-C2b/C3 + CW 审计修复：计划驱动通道（agentic.structquery.plan.enabled=true 时走
        // PlanBuilder → PlanValidator → PlanOptimizer → PhysicalPlanCompiler → SQL → PostFilter）
        if (planEnabled && planBuilder != null && planOptimizer != null && planCompiler != null) {
            try {
                StructQueryResult planned = executeWithPlan(catalog, spec, qc);
                if (planned != null) {
                    return planned;
                }
                // CY-C3：计划编译器不支持（返回 null）→ 回退编译器择优旧路径，不再直接拒绝
            } catch (IllegalStateException e) {
                // CX-C3（E5/E6）：聚合+残余谓词 fail-closed → unsupported_plan（上层回退既有链）
                if ("aggregate_with_residual_predicate".equals(e.getMessage())) {
                    auditSafely(record(qc, "REJECTED", spec, null, null, 0L, 0, 0, 0, e.getMessage()));
                    throw new RejectException("unsupported_plan", e.getMessage());
                }
                throw e;
            }
        }
        // ③编译器择优：supports 命中者取列表末位（InMemory<SQL 优先级面）
        SpecCompiler chosen = null;
        for (SpecCompiler c : compilers) {
            if (c.supports(catalog, spec)) {
                chosen = c;
            }
        }
        if (chosen == null) {
            auditSafely(record(qc, "NO_COMPILER", spec, null, null, 0L, 0, 0, 0, "no_compiler"));
            throw new RejectException("no_compiler", "无支持该规格的编译器");
        }
        long t0 = System.currentTimeMillis();
        var compiled = chosen.compile(catalog, spec);
        // CV-C5（op2）：执行函数缺位=静默空集退役（fail-closed RejectException+审计）
        if (compiled.inMemoryFace() && inMemoryFn == null) {
            auditSafely(record(qc, "EXECUTOR_MISSING", spec, null, null, 0L, 0, 0, 0,
                    "executor_missing:inMemoryFn"));
            throw new RejectException("executor_missing", "inMemoryFn 缺位（静默空集退役=fail-closed）");
        }
        if (!compiled.inMemoryFace() && sqlFn == null) {
            auditSafely(record(qc, "EXECUTOR_MISSING", spec, null, null, 0L, 0, 0, 0,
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
                    : () -> sqlFn.exec(catalog, compiled.sql(), compiled.bindings());   // CX-C4
            Future<List<StructQueryResult.Row>> f = single.submit(task);
            try {
                all = f.get(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException te) {
                f.cancel(true);
                long cost = System.currentTimeMillis() - t0;
                auditSafely(record(qc, "TIMEOUT", spec, compiled.inMemoryFace() ? null : compiled.sql(),
                        compiled.inMemoryFace() ? null : compiled.bindings(), cost, 0, 0, 0, "timeout"));
                throw new RejectException("timeout", "structquery 查询超时（" + timeoutMs + "ms）");
            } catch (ExecutionException ee) {
                long cost = System.currentTimeMillis() - t0;
                Throwable cause = ee.getCause() == null ? ee : ee.getCause();
                auditSafely(record(qc, "EXEC_ERROR", spec,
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
        // CX-C3 审计修正：SQL 面哨兵行——编译器以 limitN+1 取数，多出的一行只用于判定截断
        // （原先 SQL LIMIT=limitN，取满时也报"完整"，截断永不可见；内存面按既有口径不判）
        int limitN = spec.topN() != null && spec.topN() > 0
                ? Math.min(spec.topN(), catalog.maxTopN()) : Math.min(10, catalog.maxTopN());
        boolean sentinel = !compiled.inMemoryFace() && all.size() > limitN;
        int unknown = Math.max(0, all.size() - maxRows);
        List<StructQueryResult.Row> capped = all.size() > maxRows ? all.subList(0, maxRows) : all;
        List<StructQueryResult.Row> rows = sentinel
                ? capped.subList(0, Math.min(limitN, capped.size())) : capped;
        // CY-C2a：只有未指定 topN 而被默认上限截断才算截断（用户要的就是前 N 条）
        boolean cappedByTopN = spec.topN() != null;
        var result = new StructQueryResult(rows, all.size(), rows.size(), unknown,
                chosen.getClass().getSimpleName(),
                compiled.inMemoryFace() || (!sentinel && unknown == 0) || (cappedByTopN && unknown == 0),
                !compiled.inMemoryFace() && (unknown > 0 || (!cappedByTopN && all.size() > limitN)),
                spec.sortBy() == null ? "" : spec.sortBy());
        auditSafely(record(qc, "SUCCESS", spec, compiled.inMemoryFace() ? null : compiled.sql(),
                compiled.inMemoryFace() ? null : compiled.bindings(), costMs,
                all.size(), rows.size(), unknown, null));
        return result;
    }

    /** CW-C2b/C3 + CW 审计修复：计划驱动物理执行 + 内存 PostFilter 残余过滤。 */
    private StructQueryResult executeWithPlan(SchemaCatalog catalog, StructQuerySpec spec, QueryContext qc)
            throws Exception {
        long t0 = System.currentTimeMillis();
        var plan = planBuilder.build(catalog, spec);
        var optimized = planOptimizer.optimize(catalog, plan);
        // CX-C3 审计修正：校验优化后的计划——残余谓词（PostFilter 节点）只在这一形态出现；
        // 原先校验在优化之前，"聚合+残余谓词"门禁永不触发，聚合+COVERS 会静默返回空集
        if (planValidator != null) {
            planValidator.validate(catalog, optimized);
        }
        if (!planCompiler.supports(catalog, optimized)) {
            // CY-C3：计划编译器不支持 → 返回 null 回退编译器择优旧路径（不再直接拒绝）
            return null;
        }
        var phys = planCompiler.compile(catalog, optimized);
        if (sqlFn == null) {
            auditSafely(record(qc, "EXECUTOR_MISSING", spec, null, null, 0L, 0, 0, 0, "executor_missing:sqlFn"));
            throw new RejectException("executor_missing", "sqlFn 缺位（fail-closed）");
        }
        long timeoutMs = catalog.queryTimeoutMs();
        int maxRows = catalog.maxRows();
        List<StructQueryResult.Row> all;
        Future<List<StructQueryResult.Row>> f = queryPool.submit(
                () -> sqlFn.exec(catalog, phys.sqlStage(), phys.bindings()));   // CX-C4
        try {
            all = f.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException te) {
            f.cancel(true);
            long cost = System.currentTimeMillis() - t0;
            auditSafely(record(qc, "TIMEOUT", spec, phys.sqlStage(), phys.bindings(), cost, 0, 0, 0, "timeout"));
            throw new RejectException("timeout", "structquery 查询超时（" + timeoutMs + "ms）");
        } catch (ExecutionException ee) {
            long cost = System.currentTimeMillis() - t0;
            Throwable cause = ee.getCause() == null ? ee : ee.getCause();
            auditSafely(record(qc, "EXEC_ERROR", spec, phys.sqlStage(), phys.bindings(), cost, 0, 0, 0,
                    cause.getClass().getSimpleName() + ":" + String.valueOf(cause.getMessage())));
            if (cause instanceof Exception e) {
                throw e;
            }
            throw ee;
        }
        boolean complete = all.size() <= maxRows;
        List<StructQueryResult.Row> working = all.size() > maxRows ? all.subList(0, maxRows) : all;
        // CY-C2a：残余后过滤存在性与其可用性拆开——存在而注册表缺位=显性失败（不再静默吞）
        boolean residualPresent = phys.postStage() != null && !phys.postStage().isEmpty();
        boolean hasPostFilter = residualPresent && operatorRegistry != null;
        if (residualPresent && operatorRegistry == null) {
            auditSafely(record(qc, "NO_COMPILER", spec, phys.sqlStage(), phys.bindings(), 0L, 0, 0, 0,
                    "missing_post_filter_registry"));
            throw new RejectException("no_compiler", "缺失后过滤算子注册表");
        }
        int limitN = spec.topN() != null && spec.topN() > 0
                ? Math.min(spec.topN(), catalog.maxTopN()) : Math.min(10, catalog.maxTopN());
        // CY-C2a：用户指定 topN 的截断不算截断（要的就是前 N 条）；未指定 topN 被默认帽截断仍算截断
        //（审计修复：上一轮把两处置位删成了无条件不置，本通道对默认帽截断恒报“未截断”，
        // 与非计划通道口径不一致，下游闸门会把被截断的结果当完整结果采信）
        boolean cappedByTopN = spec.topN() != null;
        boolean truncated = false;
        if (!hasPostFilter && all.size() > limitN) {
            // CX-C3（E6）：无后过滤路径 SQL 以 topN+1 取哨兵行——哨兵行仍丢弃
            working = all.subList(0, limitN);
            truncated = !cappedByTopN;
        }
        // 内存后过滤阶段（如时间段覆盖等不可下推算子）
        if (hasPostFilter) {
            List<java.util.Map<String, Object>> maps = new java.util.ArrayList<>(working.size());
            java.util.IdentityHashMap<java.util.Map<String, Object>, StructQueryResult.Row> rowByMap =
                    new java.util.IdentityHashMap<>();
            for (StructQueryResult.Row r : working) {
                java.util.Map<String, Object> m = r.fields() == null ? java.util.Map.of() : r.fields();
                maps.add(m);
                rowByMap.put(m, r);
            }
            for (var pred : phys.postStage()) {
                PostFilter pf = operatorRegistry.resolve(catalog.field(pred.field()), pred.op());   // CX-C2：按字段分发
                if (pf == null) {
                    pf = operatorRegistry.resolve(pred.op().name());   // CX-C2：按 op 名回退=向后兼容面
                }
                if (pf == null) {
                    auditSafely(record(qc, "NO_COMPILER", spec, phys.sqlStage(), phys.bindings(),
                            System.currentTimeMillis() - t0, working.size(), 0, 0, "missing_post_filter:" + pred.op()));
                    throw new RejectException("no_compiler", "缺失后过滤算子: " + pred.op());
                }
                maps = pf.apply(maps, pred, catalog.field(pred.field()));   // CX-C1：声明随 schema 传入
            }
            List<StructQueryResult.Row> filtered = new java.util.ArrayList<>(maps.size());
            for (var m : maps) {
                StructQueryResult.Row r = rowByMap.get(m);
                if (r != null) {
                    filtered.add(r);
                }
            }
            working = filtered.size() > limitN ? filtered.subList(0, limitN) : filtered;
            if (filtered.size() > limitN) {
                truncated = !cappedByTopN;   // 后过滤截断：用户指定 topN 的不算，默认帽的算
            }
        }
        long costMs = System.currentTimeMillis() - t0;
        int unknown = Math.max(0, all.size() - maxRows);
        var result = new StructQueryResult(List.copyOf(working), all.size(), working.size(), unknown,
                planCompiler.getClass().getSimpleName(), complete, truncated,
                // complete=没有任何行被丢弃（maxRows 溢出/无 topN 的默认帽截断任一发生即 false；
                // CY-C2a：用户指定 topN 的截断不算截断）
                phys.ordering() == null ? "" : phys.ordering());
        auditSafely(record(qc, "SUCCESS", spec, phys.sqlStage(), phys.bindings(), costMs,
                all.size(), working.size(), unknown, null));
        return result;
    }

    /** CV-C5（op2）：全路径审计记录组装（entity/userId/requestId=调用方上下文面 null 透传——
     *  单实体面由业务适配提供宿主主实体名；sql/bindings 仅 SQL 面携带）。 */
    /** CX-C4：ctx 审计主体透传（null 旧调用面=entity/userId/requestId 三 null 旧行为）。 */

    private QueryAuditRecord record(QueryContext qc, String status, StructQuerySpec spec, String sql,
                                    List<Object> bindings, long costMs, Integer before, Integer after,
                                    Integer unknown, String rejectReason) {
        return new QueryAuditRecord(status,
                qc == null ? null : qc.entity(),
                QueryAuditRecord.summarize(spec), sql, bindings,
                costMs, before, after, unknown, rejectReason,
                qc == null ? null : qc.userId(),
                qc == null ? null : qc.requestId());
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
