package com.agentic.framework.structquery.exec;

import javax.sql.DataSource;

/**
 * CN-D8：只读数据源 SPI（框架面；业务 knowledge 的 ReadonlyDataSourceConfig 实现——
 * D9a SqlTemplateCompiler 的 SQL 分支执行源）。返回 null=只读源缺配（fail-closed：
 * SqlTemplateCompiler 不注册，绝不回落主库）。
 */
public interface ReadOnlyDataSourceProvider {

    DataSource readonlyDataSource();
}
