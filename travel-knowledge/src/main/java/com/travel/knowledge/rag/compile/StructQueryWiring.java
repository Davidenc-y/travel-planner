package com.travel.knowledge.rag.compile;

import com.agentic.framework.core.guard.RateLimiter;
import com.agentic.framework.structquery.compile.SpecCompiler;
import com.agentic.framework.structquery.compile.SqlTemplateCompiler;
import com.agentic.framework.structquery.exec.QueryAuditPort;
import com.agentic.framework.structquery.exec.QueryExecutor;
import com.agentic.framework.structquery.exec.ReadOnlyDataSourceProvider;
import com.agentic.framework.structquery.validate.DefaultSpecValidator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * CN-D9c：knowledge 侧三编译器装配+QueryExecutor 接线（宿主侧；总开关
 * {@code agentic.structquery.enabled=true} 才装配=框架 AutoConfig 同键休眠语义）。
 *
 * <p>CO-C3c（E-176 编译器可执行律落地）：wiring 仅注册有完整执行通道的编译器——
 * Sql（只读源 JdbcTemplate sqlFn 接线在场+声明齐 supports 面）单编译器注册；InMemory
 * （行源 List.of() 占位）/Es/Milvus（expr 产物无执行适配器，胜出即 ISE 死端）三编译器
 * **从注册表移除**（类保留+javadoc 注记：待 CP 批接线后再注册）。择优空集=QueryExecutor
 * RejectException("no_compiler")=fail-closed 诚实态（优于 expr 串进 sql 槽死端）。
 * audit=缺省 null（t_agent_trace 适配列 D 系收尾候选）；rateLimiter=共享 knowledge guard
 * 桶（QPS 预算全局共享——独立桶为远期披露项）。</p>
 */
@Slf4j
@Configuration
@ConditionalOnProperty(prefix = "agentic.structquery", name = "enabled",
        havingValue = "true", matchIfMissing = false)
public class StructQueryWiring {

    @Bean
    public SqlTemplateCompiler sqlTemplateCompiler(
            ObjectProvider<ReadOnlyDataSourceProvider> provider) {
        return new SqlTemplateCompiler(provider.getIfAvailable());
    }

    /** CW-C2b + 审计修复：计划驱动 SQL 物理编译器（plan.enabled=true 时由 QueryExecutor 消费）。 */
    @Bean
    public com.agentic.framework.structquery.compile.SqlJdbcCompiler sqlJdbcCompiler(
            ObjectProvider<ReadOnlyDataSourceProvider> provider) {
        return new com.agentic.framework.structquery.compile.SqlJdbcCompiler(provider.getIfAvailable());
    }

    /** CW-C3 + 审计修复：后过滤算子注册表（内置 COVERS → CoversPostFilter）。 */
    @Bean
    public com.agentic.framework.structquery.exec.OperatorRegistry structQueryOperatorRegistry() {
        return new com.agentic.framework.structquery.exec.DefaultOperatorRegistry();
    }

    // CO-C3c：Es/Milvus @Bean 注册移除（E-176：expr 产物无执行通道——EsSpecCompiler/
    // MilvusSpecCompiler 类保留，待 CP 批执行适配器接线后再注册；InMemory 框架 bean
    // 仍由 AutoConfig 提供但不在本 executor 编译器列表=行源占位面不注册）。

    @Bean
    public QueryExecutor structQueryExecutor(
            com.agentic.framework.structquery.schema.SchemaRegistry registry,
            com.agentic.framework.structquery.spring.StructQueryProperties properties,
            SqlTemplateCompiler sqlTemplateCompiler,
            @org.springframework.beans.factory.annotation.Qualifier("structQueryExecutorPool")
            java.util.concurrent.ExecutorService structQueryExecutorPool,
            ObjectProvider<RateLimiter> rateLimiter,
            ObjectProvider<ReadOnlyDataSourceProvider> readOnlyProvider,
            ObjectProvider<QueryAuditPort> auditPort) {
        return createExecutor(registry, properties, sqlTemplateCompiler,
                new com.agentic.framework.structquery.compile.SqlJdbcCompiler(readOnlyProvider.getIfAvailable()),
                new com.agentic.framework.structquery.exec.DefaultOperatorRegistry(),
                structQueryExecutorPool, rateLimiter, readOnlyProvider, auditPort);
    }

    private QueryExecutor createExecutor(
            com.agentic.framework.structquery.schema.SchemaRegistry registry,
            com.agentic.framework.structquery.spring.StructQueryProperties properties,
            SqlTemplateCompiler sqlTemplateCompiler,
            com.agentic.framework.structquery.compile.SqlJdbcCompiler sqlJdbcCompiler,
            com.agentic.framework.structquery.exec.OperatorRegistry operatorRegistry,
            java.util.concurrent.ExecutorService structQueryExecutorPool,
            ObjectProvider<RateLimiter> rateLimiter,
            ObjectProvider<ReadOnlyDataSourceProvider> readOnlyProvider,
            ObjectProvider<QueryAuditPort> auditPort) {
        if (!properties.isEnabled()) {
            log.info("[StructQuery] enabled=false：接线 Bean 已注册但引擎休眠（总闸面）");
        }
        // CV-C10（op1）：RateLimiter→Predicate 适配面（per-key tryAcquire 语义随迁；
        // core 依赖经 structquery-spring 传递）
        var rateLimiterRef = rateLimiter.getIfAvailable();
        java.util.function.Predicate<String> ratePermit =
                rateLimiterRef == null ? null : rateLimiterRef::tryAcquire;
        // D8/D9a：SQL 面=只读源 JdbcTemplate 有序绑定执行（缺源时 SqlTemplateCompiler
        // supports=false → 择优空集 → RejectException("no_compiler")=fail-closed 链）
        DefaultSpecValidator specValidator = new DefaultSpecValidator(registry.require("attraction"), true);
        return new QueryExecutor(
                specValidator, // SQL face 在场=allowSqlOnly true（CV-C3：实体面 registry.require）
                // CO-C3c：单编译器注册（Sql）——E-176 全链闭合=supports=true 的产物必有执行通道
                List.of(sqlTemplateCompiler),
                auditPort.getIfAvailable(),
                structQueryExecutorPool,
                ratePermit,
                (spec, cat) -> {
                    // CN-D7/D9c：内存面行源=受控载体（生产候选行源=ES/Milvus/SQL 面；内存
                    // 编译器自含过滤逻辑 serves 等价锁与无外部源面——行源披露 javadoc 面）
                    return java.util.List.of();
                },
                (sql, bindings) -> {
                    // CV-C5（op4）：每查询解析只读源+新建 JdbcTemplate（bean 期预建模板退役）
                    var ds = readOnlyProvider.stream()
                            .findFirst()
                            .map(p -> p.readonlyDataSource())
                            .orElse(null);
                    if (ds == null) {
                        throw new IllegalStateException(
                                "SQL face unreachable (readonly source missing = fail-closed)");
                    }
                    var jt = newJdbcTemplate(ds, registry.require("attraction"));
                    List<java.util.Map<String, Object>> mapRows = jt.queryForList(sql,
                            bindings.toArray());
                    return mapRows.stream()
                            .map(m -> new com.agentic.framework.structquery.model.StructQueryResult.Row(
                                    String.valueOf(m.get("id")), m))
                            .toList();
                },
                properties.isPlanEnabled(),
                new com.agentic.framework.structquery.plan.DefaultPlanBuilder(),
                new com.agentic.framework.structquery.plan.DefaultPlanValidator(specValidator),
                new com.agentic.framework.structquery.plan.DefaultPlanOptimizer(),
                sqlJdbcCompiler,
                operatorRegistry);
    }

    /** CV-C5（op4）：JDBC 护栏面——queryTimeout=ceil(queryTimeoutMs/1000)s（执行器 ms 级
     *  超时外的 statement 级兜底）、maxRows+1（溢出哨兵行=截断语义可证）；包私有=
     *  StructQueryWiringJdbcGuardTest 设定值断言缝。 */
    org.springframework.jdbc.core.JdbcTemplate newJdbcTemplate(javax.sql.DataSource ds,
            com.agentic.framework.structquery.schema.SchemaCatalog cat) {
        var jt = new org.springframework.jdbc.core.JdbcTemplate(ds);
        jt.setQueryTimeout((int) Math.ceil(cat.queryTimeoutMs() / 1000.0));
        jt.setMaxRows(cat.maxRows() + 1);
        return jt;
    }
}
