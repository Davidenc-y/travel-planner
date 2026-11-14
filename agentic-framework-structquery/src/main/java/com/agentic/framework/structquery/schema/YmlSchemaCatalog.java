package com.agentic.framework.structquery.schema;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * CN-D5a：yml 声明式 SchemaCatalog（{@code agentic.structquery.schemas.*} 绑定；
 * 业务 yml 面=attraction 契约，§三 目标架构）。缺省空目录（fields 空=field(name) 返回
 * null=validate 面白名单全拒——fail-closed 语义，非 fail-open）。
 *
 * <p>绑定形态：attraction 面 fields 直挂（单 active schema 语义=SchemaCatalog 接口无
 * schema 名参数；多 schema 扩展列 D 系后续裁决）。列权限=fields 白名单（E-171：非白名单
 * 列禁入谓词/排序）。</p>
 */
@ConfigurationProperties(prefix = "agentic.structquery.schemas")
public class YmlSchemaCatalog implements SchemaCatalog {

    /** attraction 面 fields 白名单（键=逻辑字段名，值=列定义）。缺省空=fail-closed。 */
    private Map<String, FieldDef> fields = new LinkedHashMap<>();

    /** 可排序列集合（SORT_KEY op 白名单）。 */
    private Set<String> sortKeys = new LinkedHashSet<>();

    /** topN 帽（默认 20；D5b validator topN≤maxTopN 强制）。 */
    private int maxTopN = 20;

    /** 查询超时（默认 3s；D6 QueryExecutor 面）。 */
    private long queryTimeoutMs = 3000;

    /** 行帽（默认 200；D6 面）。 */
    private int maxRows = 200;

    /** yml 字段定义（映射 SchemaCatalog.FieldSpec）。 */
    public static class FieldDef {

        private String column;

        private String type = "string";

        private Set<com.agentic.framework.structquery.model.StructQuerySpec.Op> ops = new LinkedHashSet<>();

        private String range;

        private boolean postFilterOnly;

        private boolean sqlOnly;

        public String getColumn() { return column; }

        public void setColumn(String column) { this.column = column; }

        public String getType() { return type; }

        public void setType(String type) { this.type = type; }

        public Set<com.agentic.framework.structquery.model.StructQuerySpec.Op> getOps() { return ops; }

        public void setOps(Set<com.agentic.framework.structquery.model.StructQuerySpec.Op> ops) { this.ops = ops; }

        public String getRange() { return range; }

        public void setRange(String range) { this.range = range; }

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
        return new FieldSpec(def.column, def.type, def.ops, def.range,
                def.postFilterOnly, def.sqlOnly);
    }

    @Override
    public Set<String> sortKeys() {
        return sortKeys;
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

    public Map<String, FieldDef> getFields() { return fields; }

    public void setFields(Map<String, FieldDef> fields) { this.fields = fields; }

    public Set<String> getSortKeys() { return sortKeys; }

    public void setSortKeys(Set<String> sortKeys) { this.sortKeys = sortKeys; }

    public int getMaxTopN() { return maxTopN; }

    public void setMaxTopN(int maxTopN) { this.maxTopN = maxTopN; }

    public long getQueryTimeoutMs() { return queryTimeoutMs; }

    public void setQueryTimeoutMs(long queryTimeoutMs) { this.queryTimeoutMs = queryTimeoutMs; }

    public int getMaxRows() { return maxRows; }

    public void setMaxRows(int maxRows) { this.maxRows = maxRows; }
}
