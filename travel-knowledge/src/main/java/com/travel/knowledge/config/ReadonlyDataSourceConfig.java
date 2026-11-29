package com.travel.knowledge.config;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;

/**
 * CN-D8：只读数据源（SQL 约束分支执行源；框架 {@code ReadOnlyDataSourceProvider} SPI
 * 实现）。
 *
 * <p>env 面：{@code MYSQL_RO_HOST/PORT/USER/PASSWORD}（无默认值——缺任一=缺配）。
 * 缺配 fail-closed：本 Bean 恒注册，{@link #readonlyDataSource()} 返回 null 一次并 WARN——
 * D9b SqlTemplateCompiler 启动检测到 null → 不注册（WARN），绝不回落主库（02 §五 D8）；
 * 探针语义对齐 BX-1e（只读源不阻塞主库探针）。</p>
 *
 * <p>独立 MapperScan 子包撤销披露（02 复审第二轮 D9a 修正链）：SQL 面走 JdbcTemplate
 * 无 Mapper 消费链——MapperScan 子包无承载对象，不建。</p>
 */
@Slf4j
@Configuration
public class ReadonlyDataSourceConfig {

    private volatile HikariDataSource cached;

    @Bean
    public com.agentic.framework.structquery.exec.ReadOnlyDataSourceProvider readOnlyDataSourceProvider() {
        return this::readonlyDataSource;
    }

    /** 懒建（首次访问解析 env）；缺配返回 null（fail-closed，调用方不注册 SQL 分支）。 */
    DataSource readonlyDataSource() {
        if (cached != null && !cached.isClosed()) {
            return cached;
        }
        String host = env("MYSQL_RO_HOST");
        String port = env("MYSQL_RO_PORT");
        String user = env("MYSQL_RO_USER");
        String password = env("MYSQL_RO_PASSWORD");
        if (isBlank(host) || isBlank(port) || isBlank(user)) {
            log.warn("[ReadonlyDS] 只读源缺配（MYSQL_RO_HOST/PORT/USER/PASSWORD 任一缺失）——"
                    + "SQL 约束分支不注册（fail-closed，不回落主库）");
            return null;
        }
        String url = "jdbc:mysql://" + host + ":" + port
                + "/travel_planner?useUnicode=true&characterEncoding=utf8&useSSL=false"
                + "&serverTimezone=Asia/Shanghai&connectTimeout=3000&socketTimeout=10000";
        HikariConfig hc = new HikariConfig();
        hc.setJdbcUrl(url);
        hc.setUsername(user);
        hc.setPassword(password == null ? "" : password);
        hc.setMaximumPoolSize(2);
        hc.setMinimumIdle(0);
        hc.setConnectionTimeout(3000);
        hc.setPoolName("structquery-readonly");
        hc.setReadOnly(true); // CV-C5（op4）：连接级只读护栏（池面；写路径=驱动层拒绝）
        try {
            cached = new HikariDataSource(hc);
            log.info("[ReadonlyDS] 只读数据源已建立: {}:{}/travel_planner", host, port);
            return cached;
        } catch (Exception e) {
            log.warn("[ReadonlyDS] 只读数据源建立失败（SQL 分支不注册）: {}", e.getMessage());
            return null;
        }
    }

    private static String env(String key) {
        String v = System.getenv(key);
        return isBlank(v) ? System.getProperty(key) : v;
    }

    private static boolean isBlank(String v) {
        return v == null || v.isBlank();
    }
}
