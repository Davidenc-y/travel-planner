package com.agentic.framework.structquery.model;

import java.util.List;

/** CN-D4b：结构化查询规格（02 §五 D4b 骨架逐字誊写）。 */
public record StructQuerySpec(List<Predicate> predicates, Integer topN, String sortBy,
                              DistanceClause distance) {

    /** CT-F3①：spec 级一等公民距离子句（禁塞进 predicates 三元组）——
     *  refLat/refLng=参考点；radiusKm=(0,500]（DefaultSpecValidator 帽）；
     *  sortByDistance=true → SQL 面 ORDER BY distance_km ASC。
     *  haversineKm=模板公式同源数值（SQL/RAM 两面对拍锚）。 */
    public record DistanceClause(double refLat, double refLng, double radiusKm, boolean sortByDistance) {
        public double haversineKm(double lat, double lng) {
            double dLat = Math.toRadians(lat - refLat);
            double dLng = Math.toRadians(lng - refLng);
            double a = Math.pow(Math.sin(dLat / 2), 2)
                    + Math.cos(Math.toRadians(refLat)) * Math.cos(Math.toRadians(lat))
                    * Math.pow(Math.sin(dLng / 2), 2);
            return 6371.0 * 2 * Math.asin(Math.min(1.0, Math.sqrt(a)));
        }
    }

    /** 三参兼容构造（CT-F3①：无距离面=既有调用零涟漪——Canonical 四参为新增载）。 */
    public StructQuerySpec(List<Predicate> predicates, Integer topN, String sortBy) {
        this(predicates, topN, sortBy, null);
    }

    public record Predicate(String field, Op op, Object value) {}

    public enum Op { EQ, GTE, LTE, COVERS, SORT_KEY }
}
