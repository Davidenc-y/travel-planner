package com.agentic.framework.structquery.schema;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * CV-C3（op1）：装配期校验 fail-fast 工厂——create(byName) 内逐实体校验：
 * ①selectColumns/tableFromJoin 非空 ②geo 列前缀别名 ∈ tableFromJoin 出现的别名
 * ③sortKeys ⊆ fields。校验不过=IllegalStateException（boot fail-fast，E-15 同面）。
 */
public final class DefaultSchemaRegistry {

    private static final Pattern ALIAS_PATTERN = Pattern.compile("([a-zA-Z_][a-zA-Z0-9_]*)\\.");

    private DefaultSchemaRegistry() {
    }

    public static SchemaRegistry create(Map<String, YmlSchemaCatalog> entities) {
        Map<String, SchemaCatalog> byName = new LinkedHashMap<>();
        entities.forEach((name, cat) -> {
            cat.setEntityName(name);   // CX-C4 审计修正：全仓无任何 setEntityName 调用，实体名恒为空
            validate(name, cat);
            byName.put(name, cat);
        });
        return new SchemaRegistry.Default(byName);
    }

    static void validate(String name, YmlSchemaCatalog cat) {
        if (cat.getSelectColumns() == null || cat.getSelectColumns().isEmpty()) {
            throw new IllegalStateException("schema " + name + ": selectColumns empty");
        }
        if (cat.getTableFromJoin() == null || cat.getTableFromJoin().isBlank()) {
            throw new IllegalStateException("schema " + name + ": tableFromJoin blank");
        }
        // CW-C4：启动期标识符白名单校验（selectColumns / fields.column / geo / tableFromJoin）
        SchemaIdentifierValidator.validateCatalog(name, cat);
        Set<String> joinAliases = new java.util.LinkedHashSet<>();
        Matcher m = ALIAS_PATTERN.matcher(cat.getTableFromJoin());
        while (m.find()) {
            joinAliases.add(m.group(1));
        }
        SchemaCatalog.GeoSpec geo = cat.geo();
        if (geo != null && geo.latColumn() != null && geo.lngColumn() != null) {
            for (String col : new String[]{geo.latColumn(), geo.lngColumn()}) {
                int dot = col.indexOf('.');
                if (dot <= 0) {
                    throw new IllegalStateException("schema " + name + ": geo column missing alias prefix: " + col);
                }
                String alias = col.substring(0, dot);
                if (!joinAliases.contains(alias)) {
                    throw new IllegalStateException("schema " + name + ": geo column alias not in tableFromJoin: " + col);
                }
            }
        }
        if (cat.getSortKeys() != null && cat.getFields() != null) {
            for (String sk : cat.getSortKeys()) {
                if (cat.getFields().get(sk.toLowerCase()) == null && cat.getFields().get(sk) == null) {
                    throw new IllegalStateException("schema " + name + ": sortKey not in fields: " + sk);
                }
            }
        }
    }
}
