package com.agentic.framework.structquery.model;

import java.util.List;
import java.util.Map;

/** CN-D4b / CW-C3：结构化查询结果（before/after/unknown=审计三计数；新增 complete/truncated/ordering）。 */
public record StructQueryResult(List<Row> rows, int beforeCount, int afterCount, int unknownCount,
                                String compiler, boolean complete, boolean truncated, String ordering) {

    /** 兼容既有 5 参构造（缺省 complete=true, truncated=false, ordering=""）。 */
    public StructQueryResult(List<Row> rows, int beforeCount, int afterCount, int unknownCount, String compiler) {
        this(rows, beforeCount, afterCount, unknownCount, compiler, true, false, "");
    }

    public record Row(String id, Map<String, Object> fields) {}
}
