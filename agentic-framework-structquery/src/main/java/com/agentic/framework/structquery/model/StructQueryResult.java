package com.agentic.framework.structquery.model;

import java.util.List;
import java.util.Map;

/** CN-D4b：结构化查询结果（02 §五 D4b 骨架逐字誊写；before/after/unknown=审计三计数）。 */
public record StructQueryResult(List<Row> rows, int beforeCount, int afterCount, int unknownCount,
                                String compiler) {

    public record Row(String id, Map<String, Object> fields) {}

    /** CN-D6：超时面空结果（审计落点用；rows 空+unknown=-1=非正常计数语义）。 */
    public static StructQueryResult timeoutFace() {
        return new StructQueryResult(List.of(), 0, 0, -1, "timeout");
    }
}
