package com.travel.knowledge.rag.compile;

import com.agentic.framework.core.guard.RateLimiter;
import com.agentic.framework.structquery.compile.SpecCompiler;
import com.agentic.framework.structquery.compile.SqlTemplateCompiler;
import com.agentic.framework.structquery.exec.QueryAuditPort;
import com.agentic.framework.structquery.exec.QueryExecutor;
import com.agentic.framework.structquery.exec.ReadOnlyDataSourceProvider;
import com.agentic.framework.structquery.schema.YmlSchemaCatalog;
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
 * <p>编译器列表顺序=InMemory(框架 new) → Es → Milvus → Sql（D6 择优取末位=SQL 面
 * 最高优先；Es/Milvus 面约束产物由后续执行适配消费；allowSqlOnly=true=sqlOnly 字段
 * 合法面）。audit=缺省 null（t_agent_trace 适配列 D 系收尾候选）；rateLimiter=按面
 * 独立桶（structquery 面 key）。</p>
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

    @Bean
    public EsSpecCompiler esSpecCompiler() {
        return new EsSpecCompiler();
    }

    @Bean
    public MilvusSpecCompiler milvusSpecCompiler() {
        return new MilvusSpecCompiler();
    }

    @Bean
    public QueryExecutor structQueryExecutor(
            YmlSchemaCatalog catalog,
            com.agentic.framework.structquery.StructQueryProperties properties,
            com.agentic.framework.structquery.compile.InMemoryCompiler inMemoryCompiler,
            SqlTemplateCompiler sqlTemplateCompiler,
            EsSpecCompiler esSpecCompiler,
            MilvusSpecCompiler milvusSpecCompiler,
            ObjectProvider<ReadOnlyDataSourceProvider> readOnlyProvider,
            ObjectProvider<QueryAuditPort> auditPort,
            ObjectProvider<RateLimiter> rateLimiter) {
        if (!properties.isEnabled()) {
            log.info("[StructQuery] enabled=false：接线 Bean 已注册但引擎休眠（总闸面）");
        }
        // D8/D9a：SQL 面=只读源 JdbcTemplate 有序绑定执行（缺源时 SqlTemplateCompiler
        // supports=false → 择优不选 SQL → sqlFn 不会被调=fail-closed 链）
        var jdbcTemplate = readOnlyProvider.stream()
                .findFirst()
                .map(p -> {
                    var ds = p.readonlyDataSource();
                    return ds == null ? null : new org.springframework.jdbc.core.JdbcTemplate(ds);
                })
                .orElse(null);
        return new QueryExecutor(
                new DefaultSpecValidator(catalog, true), // SQL face 在场=allowSqlOnly true
                // 择优顺序：InMemory → Es → Milvus → Sql（末位最高=SQL 面，02 §三）
                List.of(inMemoryCompiler, esSpecCompiler, milvusSpecCompiler, sqlTemplateCompiler),
                auditPort.getIfAvailable(),
                rateLimiter.getIfAvailable(),
                (spec, cat) -> {
                    // CN-D7/D9c：内存面行源=受控载体（生产候选行源=ES/Milvus/SQL 面；内存
                    // 编译器自含过滤逻辑 serves 等价锁与无外部源面——行源披露 javadoc 面）
                    return java.util.List.of();
                },
                (sql, bindings) -> {
                    if (jdbcTemplate == null) {
                        throw new IllegalStateException(
                                "SQL face unreachable (readonly source missing = fail-closed)");
                    }
                    List<java.util.Map<String, Object>> mapRows = jdbcTemplate.queryForList(sql,
                            bindings.toArray());
                    return mapRows.stream()
                            .map(m -> new com.agentic.framework.structquery.model.StructQueryResult.Row(
                                    String.valueOf(m.get("id")), m))
                            .toList();
                });
    }
}
