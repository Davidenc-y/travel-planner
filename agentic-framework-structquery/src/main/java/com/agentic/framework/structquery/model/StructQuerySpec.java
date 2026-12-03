package com.agentic.framework.structquery.model;

import java.util.List;

/** CN-D4b：结构化查询规格（02 §五 D4b 骨架逐字誊写）。
 *  CV-C4a（op1）：Spec v2 表达力——orGroups（OR 组）/Aggregate（聚合）/Op 扩
 *  NEQ/GT/LT/IN/NIN（C4b 两编译器承接渲染；C4a supports 面先 fail-closed 收缩）。
 *  方向载体=Boolean sortDesc 单源（CV-C2 已落地两编译器消费面；方案 v2 表的
 *  SortDirection 枚举不引入=方向双表示退役，偏差已登记）。 */
public record StructQuerySpec(List<Predicate> predicates, Integer topN, String sortBy,
                              DistanceClause distance, List<List<Predicate>> orGroups,
                              Aggregate aggregate, Boolean sortDesc) {

    /** CV-C4a：五参兼容构造（既有调用零涟漪；orGroups/aggregate=null）。 */
    public StructQuerySpec(List<Predicate> predicates, Integer topN, String sortBy,
                           DistanceClause distance, Boolean sortDesc) {
        this(predicates, topN, sortBy, distance, null, null, sortDesc);
    }

    /** CV-C2（op2）：四参兼容构造（sortDesc null=按 catalog FieldSpec.sortDirection 声明）。 */
    public StructQuerySpec(List<Predicate> predicates, Integer topN, String sortBy,
                           DistanceClause distance) {
        this(predicates, topN, sortBy, distance, null);
    }

    /** 三参兼容构造（CT-F3①：无距离面=既有调用零涟漪；CW-I1 实测测试调用 >10 处，按规程保留）。 */
    public StructQuerySpec(List<Predicate> predicates, Integer topN, String sortBy) {
        this(predicates, topN, sortBy, null);
    }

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

    public record Predicate(String field, Op op, Object value) {}

    /** CV-C4a（op1）：算子族扩 NEQ/GT/LT/IN/NIN（白名单语义不变——FieldSpec.ops 声明位判据）。 */
    public enum Op { EQ, NEQ, GT, LT, GTE, LTE, IN, NIN, COVERS, SORT_KEY }

    /** CV-C4a（op3）：聚合函数族（COUNT/SUM/AVG/MIN/MAX）。 */
    public enum AggFunc { COUNT, SUM, AVG, MIN, MAX }

    /** CV-C4a（op3）：聚合子句——func=COUNT 且 field=null → COUNT(*)；groupBy=null 时禁
     *  havingOp（validator having_requires_groupby）；havingValue 与 havingOp 成对
     *  （成对性双向校验=C4a 补全披露：SQL 面 HAVING AGG(col) op ? 需绑定值）。 */
    public record Aggregate(AggFunc func, String field, String groupBy, Op havingOp, Object havingValue) {}
}
