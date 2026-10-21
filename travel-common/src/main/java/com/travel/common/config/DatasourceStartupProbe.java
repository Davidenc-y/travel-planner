package com.travel.common.config;

import jakarta.annotation.PostConstruct;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * BX-1e（F-5 清偿）：数据源启动期探针。
 *
 * <p>Hikari 懒初始化使必配（datasource）不可达时呈现"服务活着但全 503"。
 * 本探针在上下文刷新期强制建池（配合 hikari.initialization-fail-timeout），
 * 不可达即抛异常终止启动进程=快速失败退出。</p>
 *
 * <p>依赖事实（已核）：travel-common pom 含 mybatis-plus-spring-boot3-starter
 * →传递 spring-jdbc+spring-boot-autoconfigure，JdbcTemplate/@ConditionalOnProperty 编译面就绪；
 * 仅 planning/knowledge 显式开启（crawl 不扫 common、gateway 无 DB）。
 * 禁用 @ConditionalOnBean(DataSource)：用户配置先于 DataSourceAutoConfiguration
 * 注册求值=恒 false 陷阱（R1-4 判例）。</p>
 */
@Configuration
@ConditionalOnProperty(name = "travel.datasource.startup-probe.enabled", matchIfMissing = false)
public class DatasourceStartupProbe {

    private final JdbcTemplate jdbcTemplate;

    public DatasourceStartupProbe(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @PostConstruct
    void probe() {
        jdbcTemplate.queryForObject("SELECT 1", Integer.class);
    }
}
