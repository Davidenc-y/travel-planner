package com.agentic.framework.structquery.model;

import java.util.List;

/** CN-D4b：结构化查询规格（02 §五 D4b 骨架逐字誊写）。 */
public record StructQuerySpec(List<Predicate> predicates, Integer topN, String sortBy) {

    public record Predicate(String field, Op op, Object value) {}

    public enum Op { EQ, GTE, LTE, COVERS, SORT_KEY }
}
