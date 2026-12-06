package com.agentic.framework.structquery.spring;

import com.agentic.framework.core.exec.AgenticExecutors;
import com.agentic.framework.structquery.schema.DefaultSchemaRegistry;
import com.agentic.framework.structquery.schema.SchemaRegistry;
import com.agentic.framework.structquery.schema.YmlSchemaCatalog;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;

import java.util.Map;

/**
 * CN-D4a：结构化查询装配骨架（E-73 双条件：类路径 ObjectMapper + {@code
 * agentic.structquery.enabled=true}，matchIfMissing=false 默认休眠）。
 *
 * <p>CV-C10（op2）：模块拆分——本类自 agentic-framework-structquery 迁入（更名
 * StructQuerySpringAutoConfiguration，包 com.agentic.framework.structquery.spring）；
 * core 模块自此纯 JDK（E-190 纯净门禁：src/main 零 org.springframework/com.travel/
 * com.agentic.framework.core import）。装配面：SchemaRegistry bean（C3 装配期校验
 * fail-fast）+ ExecutorService 查询池 bean（CO-E2 语义随迁，@ConditionalOnMissingBean=
 * 宿主可覆写；@Bean(destroyMethod="shutdown") 停机面）。YmlSchemaCatalog 本拍**不迁**：
 * C3 已退役其 @ConfigurationProperties（纯 JDK 载体），且 core DefaultSchemaRegistry
 * 以其为 create/validate 载体——迁移即造 core→spring 反向依赖（偏差登记）。</p>
 *
 * <p>CV-C10 抓修（C3 遗留缺陷，装配测试首弹实锚）：StructQuerySchemaProperties 对象面
 * （对象唯一属性=Map&lt;String,POJO&gt;）在 Boot 3.5 JavaBeanBinder 下不绑定（对照矩阵：
 * 同源 mapOf 面 ✓/标量对象面 ✓/POJO-map 对象面 ✗ 含加标量属性对照 ✗——四探针判例），
 * C3 起 enabled=true 即 boot 断（registry 空+require 抛）。修复=registry bean 改经
 * Binder.get(environment) + Bindable.mapOf 面（实锚绿面），StructQuerySchemaProperties
 * 载体退役（从未绑定成功=死载体删除）。旧前缀 WARN 扫描面保留。</p>
 *
 * <p>CT-audit2（P0，激活面首弹）教训保留：properties 类经 {@code
 * @EnableConfigurationProperties} 注册，禁再叠加显式 @Bean=双注册歧义。</p>
 */
@AutoConfiguration
@ConditionalOnClass(ObjectMapper.class)
@ConditionalOnProperty(prefix = "agentic.structquery", name = "enabled",
        havingValue = "true", matchIfMissing = false)
@Slf4j
@EnableConfigurationProperties(StructQueryProperties.class)
public class StructQuerySpringAutoConfiguration {

    /** CV-C10（op2/C3 缺陷修复）：多实体 SchemaRegistry 装配——绑定经 Binder.get(env)+
     *  Bindable.mapOf（POJO-map 对象面不绑定的四探针判例见类 javadoc）；装配期校验
     *  fail-fast=DefaultSchemaRegistry.create；旧前缀键 → WARN 提示迁移，不双读。 */
    @org.springframework.context.annotation.Bean
    @ConditionalOnMissingBean
    public SchemaRegistry structQuerySchemaRegistry(
            org.springframework.core.env.Environment environment) {
        for (org.springframework.core.env.PropertySource<?> ps :
                ((org.springframework.core.env.ConfigurableEnvironment) environment).getPropertySources()) {
            if (ps instanceof org.springframework.core.env.EnumerablePropertySource<?> eps) {
                for (String key : eps.getPropertyNames()) {
                    if (key.startsWith("agentic.structquery.schemas.")) {
                        log.warn("[StructQuery] 旧键 agentic.structquery.schemas.* 已废弃，请迁移到 agentic.structquery.entities.<name>.*");
                        break;
                    }
                }
            }
        }
        Map<String, YmlSchemaCatalog> entities = Binder.get(environment)
                .bind("agentic.structquery.entities",
                        Bindable.mapOf(String.class, YmlSchemaCatalog.class))
                .orElseGet(Map::of);
        return DefaultSchemaRegistry.create(entities);
    }

    /** CX-F5 门禁面：计划驱动 SQL 物理编译器（宿主可覆写；原 knowledge Wiring 内联 new
     *  迁入=框架单点构造，CX-C5 wiring_inline_new 门禁面）。 */
    @org.springframework.context.annotation.Bean
    @ConditionalOnMissingBean
    public com.agentic.framework.structquery.compile.SqlJdbcCompiler sqlJdbcCompiler(
            org.springframework.beans.factory.ObjectProvider<com.agentic.framework.structquery.exec.ReadOnlyDataSourceProvider> provider) {
        return new com.agentic.framework.structquery.compile.SqlJdbcCompiler(provider.getIfAvailable());
    }

    /** CX-F5 门禁面：后过滤算子注册表（内置 COVERS → CoversPostFilter；宿主可覆写）。 */
    @org.springframework.context.annotation.Bean
    @ConditionalOnMissingBean
    public com.agentic.framework.structquery.exec.OperatorRegistry structQueryOperatorRegistry() {
        return new com.agentic.framework.structquery.exec.DefaultOperatorRegistry();
    }

    /** CX-F8：schema 热更刷新器（EnvironmentChangeEvent 命中 agentic.structquery.entities
     *  前缀→重绑整表 stage 校验成功后 Default.replace；失败保留旧表）。 */
    @org.springframework.context.annotation.Bean
    @ConditionalOnMissingBean
    // 审计补做：仅当注册表确为默认实现、且宿主带 spring-cloud-context 时装配（否则不装配=无热更，而非启动失败）
    @org.springframework.boot.autoconfigure.condition.ConditionalOnBean(
            value = com.agentic.framework.structquery.schema.SchemaRegistry.Default.class)
    @org.springframework.boot.autoconfigure.condition.ConditionalOnClass(
            name = "org.springframework.cloud.context.environment.EnvironmentChangeEvent")
    public StructQuerySchemaRefresher structQuerySchemaRefresher(
            com.agentic.framework.structquery.schema.SchemaRegistry.Default registry,
            org.springframework.core.env.Environment environment) {
        return new StructQuerySchemaRefresher(registry, environment);
    }

    /** CV-C10（op1/op2）：查询执行池（CO-E2 语义随迁——AgenticExecutors 注册表可观测+
     *  ExecutorRegistryLifecycle @PreDestroy 全局停机；宿主可自带 ExecutorService 覆写）。 */
    @org.springframework.context.annotation.Bean(destroyMethod = "shutdown")
    @ConditionalOnMissingBean(name = "structQueryExecutorPool")
    public java.util.concurrent.ExecutorService structQueryExecutorPool() {
        return AgenticExecutors.createVirtual("structquery-exec");
    }
}
