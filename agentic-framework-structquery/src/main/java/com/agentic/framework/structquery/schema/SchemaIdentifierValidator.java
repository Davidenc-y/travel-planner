package com.agentic.framework.structquery.schema;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * CW-C4：schema 标识符启动期校验器（纯 JDK）——校验 selectColumns、字段 column、geo 列与 tableFromJoin，
 * 不合规抛 IllegalStateException（只报实体/字段名与位置，不回显非法值）。
 */
public final class SchemaIdentifierValidator {

    private static final Pattern IDENTIFIER =
            Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)?$");

    private static final Set<String> JOIN_KEYWORDS = Set.of(
            "JOIN", "ON", "AS", "LEFT", "RIGHT", "INNER", "OUTER", "CROSS", "AND", "OR", "=");

    private SchemaIdentifierValidator() {
    }

    /** 校验单个列标识符（table.col 或 col）。 */
    public static void validateColumn(String entity, String location, String column) {
        if (column == null || column.isBlank() || !IDENTIFIER.matcher(column).matches()) {
            throw new IllegalStateException("schema " + entity + ": invalid identifier at " + location);
        }
    }

    /** 校验 table-from-join 片段（拒注释符/分号/非白名单记号）。 */
    public static void validateTableFromJoin(String entity, String tableFromJoin) {
        if (tableFromJoin == null || tableFromJoin.isBlank()) {
            throw new IllegalStateException("schema " + entity + ": invalid tableFromJoin");
        }
        if (tableFromJoin.contains("--") || tableFromJoin.contains("/*")
                || tableFromJoin.contains("*/") || tableFromJoin.contains(";")) {
            throw new IllegalStateException("schema " + entity + ": forbidden token in tableFromJoin");
        }
        String normalized = tableFromJoin.replace("=", " = ");
        String[] tokens = normalized.trim().split("\\s+");
        for (int i = 0; i < tokens.length; i++) {
            String tok = tokens[i];
            if (tok.isEmpty()) {
                continue;
            }
            if (JOIN_KEYWORDS.contains(tok.toUpperCase())) {
                continue;
            }
            if (!IDENTIFIER.matcher(tok).matches()) {
                throw new IllegalStateException("schema " + entity + ": invalid join token at index " + i);
            }
        }
    }

    /** 校验完整 YmlSchemaCatalog 的全部标识符面。 */
    public static void validateCatalog(String entity, YmlSchemaCatalog cat) {
        validateTableFromJoin(entity, cat.getTableFromJoin());
        List<String> selectCols = cat.getSelectColumns();
        if (selectCols != null) {
            for (int i = 0; i < selectCols.size(); i++) {
                validateColumn(entity, "selectColumns[" + i + "]", selectCols.get(i));
            }
        }
        Map<String, YmlSchemaCatalog.FieldDef> fields = cat.getFields();
        if (fields != null) {
            for (var entry : fields.entrySet()) {
                if (entry.getValue() != null) {
                    validateColumn(entity, "fields." + entry.getKey(), entry.getValue().getColumn());
                }
            }
        }
        SchemaCatalog.GeoSpec geo = cat.geo();
        if (geo != null) {
            if (geo.latColumn() != null && !geo.latColumn().isBlank()) {
                validateColumn(entity, "geo.latColumn", geo.latColumn());
            }
            if (geo.lngColumn() != null && !geo.lngColumn().isBlank()) {
                validateColumn(entity, "geo.lngColumn", geo.lngColumn());
            }
        }
    }
}
