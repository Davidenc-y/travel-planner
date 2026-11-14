package com.agentic.framework.structquery.schema;

import java.util.Set;

/** CN-D4b：schema 目录 SPI（列权限/白名单/帽——yml 声明面，D5a YmlSchemaCatalog 落地）。 */
public interface SchemaCatalog {

    FieldSpec field(String name);

    Set<String> sortKeys();

    int maxTopN();

    long queryTimeoutMs();

    int maxRows();

    record FieldSpec(String column, String type, Set<com.agentic.framework.structquery.model.StructQuerySpec.Op> ops,
                     String range, boolean postFilterOnly, boolean sqlOnly) {
    }
}
