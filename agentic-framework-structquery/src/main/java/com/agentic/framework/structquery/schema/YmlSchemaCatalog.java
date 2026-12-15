package com.agentic.framework.structquery.schema;


import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * CN-D5a：yml 声明式 SchemaCatalog（{@code agentic.structquery.schemas.*} 绑定；
 * 业务 yml 面=中性示例 entity 契约（宿主业务形态自持），§三 目标架构）。缺省空目录（fields 空=field(name) 返回
 * null=validate 面白名单全拒——fail-closed 语义，非 fail-open）。
 *
 * <p>绑定形态：示例 entity 面 fields 直挂（单 active schema 语义=SchemaCatalog 接口无
 * schema 名参数；多 schema 扩展列 D 系后续裁决）。列权限=fields 白名单（E-171：非白名单
 * 列禁入谓词/排序）。</p>
 */
// CV-C3（op2）：@ConfigurationProperties 退役（绑定改形至 StructQuerySchemaProperties
// "agentic.structquery.entities.<name>" Map 面；本类=普通可绑定载体）
public class YmlSchemaCatalog implements SchemaCatalog {

    /** 示例 entity 面 fields 白名单（键=逻辑字段名，值=列定义）。缺省空=fail-closed。 */
    private Map<String, FieldDef> fields = new LinkedHashMap<>();

    /** 可排序列集合（SORT_KEY op 白名单）。 */
    private Set<String> sortKeys = new LinkedHashSet<>();

    /** CY-C2a：目录级开关——放行全局聚合（缺省 false=旧行为；yml allow-global-aggregate）。 */
    private boolean allowGlobalAggregate = false;

    /** CY-C2a：目录级开关——放行纯排序（缺省 false=旧行为；yml allow-global-sort）。 */
    private boolean allowGlobalSort = false;

    /** topN 帽（默认 20；D5b validator topN≤maxTopN 强制）。 */
    private int maxTopN = 20;

    /** 查询超时（默认 3s；D6 QueryExecutor 面）。 */
    private long queryTimeoutMs = 3000;

    /** 行帽（默认 200；D6 面）。 */
    private int maxRows = 200;

    /** CO-C3a：SQL 模板 FROM/JOIN 段声明（catalog 级；缺省空=SQL 面不可用 fail-closed 保持）。 */
    private String tableFromJoin = "";

    /** CO-C3a：SQL 模板 SELECT 列清单（缺省空=SQL 面不可用）。 */
    private java.util.List<String> selectColumns = new java.util.ArrayList<>();

    /** CV-C1（op1）：坐标列对（agentic.structquery.schemas.geo.lat-column/lng-column）。 */
    private Geo geo = new Geo();

    public Geo getGeo() {
        return geo;
    }

    public void setGeo(Geo geo) {
        this.geo = geo;
    }

    @Override
    public GeoSpec geo() {
        // CV-C3：空白声明=null（无 geo=距离面跳过=既有条件化语义）
        if (geo.latColumn == null || geo.latColumn.isBlank()
                || geo.lngColumn == null || geo.lngColumn.isBlank()) {
            return null;
        }
        return new GeoSpec(geo.latColumn, geo.lngColumn);
    }

    /** 坐标列对载体。 */
    public static class Geo {
        private String latColumn = "";
        private String lngColumn = "";

        public String getLatColumn() {
            return latColumn;
        }

        public void setLatColumn(String latColumn) {
            this.latColumn = latColumn;
        }

        public String getLngColumn() {
            return lngColumn;
        }

        public void setLngColumn(String lngColumn) {
            this.lngColumn = lngColumn;
        }
    }

    /** yml 字段定义（映射 SchemaCatalog.FieldSpec）。 */
    public static class FieldDef {

        private String column;

        private String type = "string";

        private Set<com.agentic.framework.structquery.model.StructQuerySpec.Op> ops = new LinkedHashSet<>();

        private String range;

        private boolean postFilterOnly;

        private boolean sqlOnly;

        /** CO-C3a：排序方向声明（InMemoryCompiler C3b 消费；缺省 desc=现行为）。 */
        private String sortDirection = "desc";

        /** CO-C3a：SELECT 别名声明（SQL 模板外置 C3b 消费；缺省 null=无别名）。 */
        private String selectAlias;

        /** CV-C4a（op4）：聚合函数白名单（yml agg-ops 可选；缺省 null=FieldSpec compact
         *  按 type 派生——数值型 {SUM,AVG,MIN,MAX}，其余空集；COUNT(field) 须显式声明）。 */
        private java.util.Set<com.agentic.framework.structquery.model.StructQuerySpec.AggFunc> aggOps;

        /** CV-C6a：字段描述（C3 yml description 声明的绑定面；NL schema 渲染消费）。 */
        private String description;

        /** CW-C3/C4 + 审计修复：算子能力声明（capabilities.<OP>.{sql,memory}）、值契约、时效、字典。 */
        private Map<String, Map<String, Boolean>> capabilities;

        private String valueContract;

        private String freshness;

        private String dictionary;

        /** CX-C1：后过滤声明（post-filter 块绑定面；缺位=null=算子内置缺省）。 */
        private SchemaCatalog.FieldSpec.PostFilterSpec postFilter;

        public SchemaCatalog.FieldSpec.PostFilterSpec getPostFilter() { return postFilter; }

        public void setPostFilter(SchemaCatalog.FieldSpec.PostFilterSpec postFilter) { this.postFilter = postFilter; }

        public Map<String, Map<String, Boolean>> getCapabilities() { return capabilities; }

        public void setCapabilities(Map<String, Map<String, Boolean>> capabilities) { this.capabilities = capabilities; }

        public String getValueContract() { return valueContract; }

        public void setValueContract(String valueContract) { this.valueContract = valueContract; }

        public String getFreshness() { return freshness; }

        public void setFreshness(String freshness) { this.freshness = freshness; }

        public String getDictionary() { return dictionary; }

        public void setDictionary(String dictionary) { this.dictionary = dictionary; }

        public String getSortDirection() { return sortDirection; }

        public void setSortDirection(String sortDirection) { this.sortDirection = sortDirection; }

        public String getSelectAlias() { return selectAlias; }

        public void setSelectAlias(String selectAlias) { this.selectAlias = selectAlias; }

        public java.util.Set<com.agentic.framework.structquery.model.StructQuerySpec.AggFunc> getAggOps() { return aggOps; }

        public void setAggOps(java.util.Set<com.agentic.framework.structquery.model.StructQuerySpec.AggFunc> aggOps) { this.aggOps = aggOps; }

        public String getDescription() { return description; }

        public void setDescription(String description) { this.description = description; }

        public String getColumn() { return column; }

        public void setColumn(String column) { this.column = column; }

        public String getType() { return type; }

        public void setType(String type) { this.type = type; }

        public Set<com.agentic.framework.structquery.model.StructQuerySpec.Op> getOps() { return ops; }

        public void setOps(Set<com.agentic.framework.structquery.model.StructQuerySpec.Op> ops) { this.ops = ops; }

        public String getRange() { return range; }

        public void setRange(String range) {
            // CX-C2：构造期 range 声明解析校验（min,max 双 double；畸形=启动期 ISE——
            // DefaultSpecValidator 运行期 parse 由此保证可解析）
            if (range != null && !range.isBlank()) {
                String[] parts = range.split(",");
                if (parts.length != 2) {
                    throw new IllegalStateException("range must be 'min,max': " + range);
                }
                try {
                    Double.parseDouble(parts[0].trim());
                    Double.parseDouble(parts[1].trim());
                } catch (NumberFormatException ex) {
                    throw new IllegalStateException("range parse failed: " + range, ex);
                }
            }
            this.range = range;
        }

        public boolean isPostFilterOnly() { return postFilterOnly; }

        public void setPostFilterOnly(boolean postFilterOnly) { this.postFilterOnly = postFilterOnly; }

        public boolean isSqlOnly() { return sqlOnly; }

        public void setSqlOnly(boolean sqlOnly) { this.sqlOnly = sqlOnly; }
    }

    @Override
    public FieldSpec field(String name) {
        FieldDef def = fields.get(name);
        if (def == null) {
            return null; // fail-closed：非白名单列=不可用（D5b validator 全拒）
        }
        Map<String, OpCapability> caps = Map.of();
        if (def.capabilities != null && !def.capabilities.isEmpty()) {
            Map<String, OpCapability> parsed = new LinkedHashMap<>();
            for (Map.Entry<String, Map<String, Boolean>> e : def.capabilities.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    boolean sql = Boolean.TRUE.equals(e.getValue().get("sql"));
                    boolean mem = Boolean.TRUE.equals(e.getValue().get("memory"));
                    parsed.put(e.getKey().trim().toUpperCase(), new OpCapability(sql, mem));
                }
            }
            caps = Map.copyOf(parsed);
        }
        return new FieldSpec(def.column, def.type, def.ops, def.range,
                def.postFilterOnly, def.sqlOnly, def.sortDirection, def.selectAlias, def.aggOps,
                caps, def.valueContract, def.freshness, def.dictionary, def.postFilter);
    }

    @Override
    public Set<String> sortKeys() {
        return sortKeys;
    }

    /** CY-C2a：全局聚合放行开关（缺省 false=旧行为）。 */
    @Override
    public boolean allowGlobalAggregate() {
        return allowGlobalAggregate;
    }

    /** CY-C2a：纯排序放行开关（缺省 false=旧行为）。 */
    @Override
    public boolean allowGlobalSort() {
        return allowGlobalSort;
    }

    /** CV-C6a：字段名枚举（NL schema 渲染面；fields 键集单源）。 */
    @Override
    public java.util.Set<String> fieldNames() {
        return fields.keySet();
    }

    /** CV-C6a：字段描述读回（FieldDef.description；缺位=null）。 */
    @Override
    public String fieldDescription(String name) {
        FieldDef def = fields.get(name);
        return def == null ? null : def.description;
    }

    @Override
    public int maxTopN() {
        return maxTopN;
    }

    @Override
    public long queryTimeoutMs() {
        return queryTimeoutMs;
    }

    @Override
    public int maxRows() {
        return maxRows;
    }

    /** CO-C3a：SQL 面声明读回（缺省空=fail-closed；绑定载体=kn yml schema 块两键）。 */
    @Override
    public String tableFromJoin() {
        return tableFromJoin;
    }

    /** CO-C3a：SELECT 列清单读回（缺省空=SQL 面不可用）。 */
    @Override
    public java.util.List<String> selectColumns() {
        return selectColumns;
    }

    public String getTableFromJoin() { return tableFromJoin; }

    public void setTableFromJoin(String tableFromJoin) { this.tableFromJoin = tableFromJoin; }

    public java.util.List<String> getSelectColumns() { return selectColumns; }

    public void setSelectColumns(java.util.List<String> selectColumns) { this.selectColumns = selectColumns; }

    public Map<String, FieldDef> getFields() { return fields; }

    public void setFields(Map<String, FieldDef> fields) { this.fields = fields; }

    /** CX-C4：实体名（QueryContext 审计主体面）。 */
    private String entityName = "";

    public String getEntityName() { return entityName; }

    public void setEntityName(String entityName) { this.entityName = entityName == null ? "" : entityName; }

    @Override
    public String entityName() { return entityName; }

    /** CX-C2：构造期 range 声明解析校验（min,max 双 double；畸形=启动期 ISE——
     *  DefaultSpecValidator 运行期 parse 由此保证可解析）。 */
    /** CX-C2：构造期 range 声明解析校验（setter 面即构造期——畸形=启动期 ISE，
     *  DefaultSpecValidator 运行期 parse 由此保证可解析）。 */
    public void validateRanges() {
        if (fields == null) {
            return;
        }
        for (var e : fields.entrySet()) {
            String range = e.getValue().getRange();
            if (range == null || range.isBlank()) {
                continue;
            }
            String[] parts = range.split(",");
            if (parts.length != 2) {
                throw new IllegalStateException(
                        "range must be 'min,max': field=" + e.getKey() + " range=" + range);
            }
            try {
                Double.parseDouble(parts[0].trim());
                Double.parseDouble(parts[1].trim());
            } catch (NumberFormatException ex) {
                throw new IllegalStateException(
                        "range parse failed: field=" + e.getKey() + " range=" + range, ex);
            }
        }
    }

    public Set<String> getSortKeys() { return sortKeys; }

    public void setSortKeys(Set<String> sortKeys) { this.sortKeys = sortKeys; }

    /** CY-C2a：yml 属性绑定面（allow-global-aggregate / allow-global-sort）。 */
    public boolean isAllowGlobalAggregate() { return allowGlobalAggregate; }

    public void setAllowGlobalAggregate(boolean allowGlobalAggregate) { this.allowGlobalAggregate = allowGlobalAggregate; }

    public boolean isAllowGlobalSort() { return allowGlobalSort; }

    public void setAllowGlobalSort(boolean allowGlobalSort) { this.allowGlobalSort = allowGlobalSort; }

    public int getMaxTopN() { return maxTopN; }

    public void setMaxTopN(int maxTopN) { this.maxTopN = maxTopN; }

    public long getQueryTimeoutMs() { return queryTimeoutMs; }

    public void setQueryTimeoutMs(long queryTimeoutMs) { this.queryTimeoutMs = queryTimeoutMs; }

    public int getMaxRows() { return maxRows; }

    public void setMaxRows(int maxRows) { this.maxRows = maxRows; }
}
