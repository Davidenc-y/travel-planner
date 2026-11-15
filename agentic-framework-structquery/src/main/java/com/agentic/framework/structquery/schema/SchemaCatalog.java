package com.agentic.framework.structquery.schema;

import java.util.List;
import java.util.Set;

/** CN-D4b：schema 目录 SPI（列权限/白名单/帽——yml 声明面，D5a YmlSchemaCatalog 落地）。
 *  CO-C3a（2026-11-14）：SQL 面声明扩展——catalog 级 tableFromJoin/selectColumns 缺省空
 *  （SQL 面不可用=fail-closed 语义保持；C3b TEMPLATE_HEAD 外置消费面）；FieldSpec 扩
 *  sortDirection/selectAlias 两组件（六参兼容构造委托缺省 desc/null——既有直构零随迁，
 *  与 FieldDef 字段初始化同值）。接口新增一律 default=单实现兼容。 */
public interface SchemaCatalog {

    FieldSpec field(String name);

    Set<String> sortKeys();

    int maxTopN();

    long queryTimeoutMs();

    int maxRows();

    /** CO-C3a：SQL 模板 FROM/JOIN 段声明（catalog 级；缺省空=SQL 面不可用，C3b supports 收缩消费）。 */
    default String tableFromJoin() { return ""; }

    /** CO-C3a：SQL 模板 SELECT 列清单声明（逐字列名；缺省空=SQL 面不可用）。 */
    default List<String> selectColumns() { return List.of(); }

    record FieldSpec(String column, String type, Set<com.agentic.framework.structquery.model.StructQuerySpec.Op> ops,
                     String range, boolean postFilterOnly, boolean sqlOnly,
                     String sortDirection, String selectAlias) {

        /** CO-C3a：六参兼容构造（既有直构零随迁；缺省 desc/null 与 FieldDef 初始化一致）。 */
        public FieldSpec(String column, String type, Set<com.agentic.framework.structquery.model.StructQuerySpec.Op> ops,
                         String range, boolean postFilterOnly, boolean sqlOnly) {
            this(column, type, ops, range, postFilterOnly, sqlOnly, "desc", null);
        }
    }
}
