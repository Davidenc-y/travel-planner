package com.agentic.framework.structquery.schema;

import java.util.List;
import java.util.Set;

/** CN-D4b：schema 目录 SPI（列权限/白名单/帽——yml 声明面，D5a YmlSchemaCatalog 落地）。
 *  CO-C3a（2026-11-14）：SQL 面声明扩展——catalog 级 tableFromJoin/selectColumns 缺省空
 *  （SQL 面不可用=fail-closed 语义保持；C3b TEMPLATE_HEAD 外置消费面）；FieldSpec 扩
 *  sortDirection/selectAlias 两组件（六参兼容构造委托缺省 desc/null——既有直构零随迁，
 *  与 FieldDef 字段初始化同值）。接口新增一律 default=单实现兼容。
 *  CV-C4a（op4）：FieldSpec 扩 aggOps 组件（yml agg-ops 可选声明；null=compact 构造按
 *  type 派生缺省——数值型 {SUM,AVG,MIN,MAX}，其余空集；COUNT(field) 须显式声明；
 *  八参兼容构造=既有直构零随迁）。 */
public interface SchemaCatalog {

    /** CY-C2a：目录级开关——放行全局聚合（无 groupBy 的聚合）；缺省 false=旧行为。 */
    default boolean allowGlobalAggregate() {
        return false;
    }

    /** CY-C2a：目录级开关——放行纯排序（无谓词无聚合只排序取 topN）；缺省 false=旧行为。 */
    default boolean allowGlobalSort() {
        return false;
    }

    FieldSpec field(String name);

    /** CV-C6a：字段名枚举面（NL schema 渲染用；缺省空=无枚举能力=渲染面跳过该实体字段清单）。 */
    default java.util.Set<String> fieldNames() {
        return java.util.Set.of();
    }

    /** CV-C6a：字段描述面（C3 yml description 声明的消费面=NL 渲染；缺省 null=无描述）。 */
    default String fieldDescription(String name) {
        return null;
    }

    Set<String> sortKeys();

    int maxTopN();

    long queryTimeoutMs();

    int maxRows();

    /** CO-C3a：SQL 模板 FROM/JOIN 段声明（catalog 级；缺省空=SQL 面不可用，C3b supports 收缩消费）。 */
    default String tableFromJoin() { return ""; }

    /** CO-C3a：SQL 模板 SELECT 列清单声明（逐字列名；缺省空=SQL 面不可用）。 */
    default List<String> selectColumns() { return List.of(); }

    /** CX-C4：实体名读回（QueryContext 审计主体面；缺省空=YmlSchemaCatalog 逐项 setName）。 */
    default String entityName() { return ""; }

    /** CV-C1（op1）：坐标列声明（缺省 null=距离面不可编译 fail-closed；C1 框架中立化——
     *  坐标列来自业务 yml 声明而非框架硬编码）。 */
    default GeoSpec geo() { return null; }

    /** CV-C1（op1）：坐标列对（lat/lng 列全名；校验放 C3 registry 装配期——别名前缀）。 */
    record GeoSpec(String latColumn, String lngColumn) {
    }

    /** CW-C3：算子执行能力声明（sql=可下推 SQL；memory=可内存后过滤）。 */
    record OpCapability(boolean sql, boolean memory) {}

    record FieldSpec(String column, String type, Set<com.agentic.framework.structquery.model.StructQuerySpec.Op> ops,
                     String range, boolean postFilterOnly, boolean sqlOnly,
                     String sortDirection, String selectAlias,
                     Set<com.agentic.framework.structquery.model.StructQuerySpec.AggFunc> aggOps,
                     java.util.Map<String, OpCapability> capabilities,
                     String valueContract, String freshness, String dictionary,
                     PostFilterSpec postFilter) {

        /** CX-C1：后过滤算子读取数据所需的全声明（框架零业务字面量；未声明=算子内置缺省）。 */
        public record PostFilterSpec(String column, java.util.List<String> allDayValues,
                                     java.util.List<String> segmentSeparators,
                                     java.util.List<String> rangeSeparators) {
        }

        /** CV-C4a（op4）/ CW-C3 / CW-C4：compact——aggOps null 按 type 派生缺省；capabilities null → 空 Map。 */
        public FieldSpec {
            if (aggOps == null) {
                aggOps = isNumericType(type)
                        ? Set.of(com.agentic.framework.structquery.model.StructQuerySpec.AggFunc.SUM,
                                com.agentic.framework.structquery.model.StructQuerySpec.AggFunc.AVG,
                                com.agentic.framework.structquery.model.StructQuerySpec.AggFunc.MIN,
                                com.agentic.framework.structquery.model.StructQuerySpec.AggFunc.MAX)
                        : Set.of();
            }
            if (capabilities == null) {
                capabilities = java.util.Map.of();
            }
        }

        /** CW-C4：十参兼容构造（valueContract/freshness/dictionary 缺省 null）。 */
        public FieldSpec(String column, String type, Set<com.agentic.framework.structquery.model.StructQuerySpec.Op> ops,
                         String range, boolean postFilterOnly, boolean sqlOnly,
                         String sortDirection, String selectAlias,
                         Set<com.agentic.framework.structquery.model.StructQuerySpec.AggFunc> aggOps,
                         java.util.Map<String, OpCapability> capabilities) {
            this(column, type, ops, range, postFilterOnly, sqlOnly, sortDirection, selectAlias,
                    aggOps, capabilities, null, null, null, null);
        }

        /** CX-C1：十三参兼容构造（postFilter 缺省 null=算子内置缺省）。 */
        public FieldSpec(String column, String type, Set<com.agentic.framework.structquery.model.StructQuerySpec.Op> ops,
                         String range, boolean postFilterOnly, boolean sqlOnly,
                         String sortDirection, String selectAlias,
                         Set<com.agentic.framework.structquery.model.StructQuerySpec.AggFunc> aggOps,
                         java.util.Map<String, OpCapability> capabilities,
                         String valueContract, String freshness, String dictionary) {
            this(column, type, ops, range, postFilterOnly, sqlOnly, sortDirection, selectAlias,
                    aggOps, capabilities, valueContract, freshness, dictionary, null);
        }

        /** CW-C3：九参兼容构造（capabilities=空 Map=全下推旧行为）。 */
        public FieldSpec(String column, String type, Set<com.agentic.framework.structquery.model.StructQuerySpec.Op> ops,
                         String range, boolean postFilterOnly, boolean sqlOnly,
                         String sortDirection, String selectAlias,
                         Set<com.agentic.framework.structquery.model.StructQuerySpec.AggFunc> aggOps) {
            this(column, type, ops, range, postFilterOnly, sqlOnly, sortDirection, selectAlias, aggOps, java.util.Map.of());
        }

        /** CO-C3a：六参兼容构造（既有直构零随迁；缺省 desc/null 与 FieldDef 初始化一致）。 */
        public FieldSpec(String column, String type, Set<com.agentic.framework.structquery.model.StructQuerySpec.Op> ops,
                         String range, boolean postFilterOnly, boolean sqlOnly) {
            this(column, type, ops, range, postFilterOnly, sqlOnly, "desc", null, null);
        }

        /** CO-C3a/CV-C4a：八参兼容构造（既有直构零随迁；aggOps 走 compact 派生）。 */
        public FieldSpec(String column, String type, Set<com.agentic.framework.structquery.model.StructQuerySpec.Op> ops,
                         String range, boolean postFilterOnly, boolean sqlOnly,
                         String sortDirection, String selectAlias) {
            this(column, type, ops, range, postFilterOnly, sqlOnly, sortDirection, selectAlias, null);
        }

        private static boolean isNumericType(String type) {
            if (type == null) {
                return false;
            }
            return switch (type.toLowerCase()) {
                case "double", "decimal", "int", "long", "float", "number" -> true;
                default -> false;
            };
        }
    }
}
