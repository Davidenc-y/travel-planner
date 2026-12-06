package com.agentic.framework.structquery.plan;

import java.util.List;
import java.util.Map;

/** CW-C2a：逻辑查询计划（纯 JDK，零 Spring）。SQL 能下推的下推，不能的留 PostFilter。
 *  实现面=同文件嵌套 record（permits 由编译器同文件推断）。 */
public sealed interface LogicalPlan
        permits LogicalPlan.Scan, LogicalPlan.Filter, LogicalPlan.OrFilter, LogicalPlan.DistanceFilter,
                LogicalPlan.Aggregate, LogicalPlan.Sort, LogicalPlan.Limit, LogicalPlan.PostFilter {

    /** 扫描根（entity 名）。 */
    record Scan(String entity) implements LogicalPlan {}

    /** AND 谓词合取（conjuncts 非空）。 */
    record Filter(LogicalPlan in, List<Predicate> conjuncts) implements LogicalPlan {}

    /** OR 谓词组（groups 每组内 AND、组间 OR）。 */
    record OrFilter(LogicalPlan in, List<List<Predicate>> groups) implements LogicalPlan {}

    /** 距离过滤（radiusKm=(0,500]；sortByDistance=true → Sort 面用 distance_km 升序）。 */
    record DistanceFilter(LogicalPlan in, GeoPoint ref, double radiusKm, boolean sortByDistance)
            implements LogicalPlan {}

    /** 聚合（func=COUNT 且 field=null → COUNT(*)；havingOp/havingValue 成对）。 */
    record Aggregate(LogicalPlan in, com.agentic.framework.structquery.model.StructQuerySpec.AggFunc func,
                     String field, List<String> groupBy,
                     com.agentic.framework.structquery.model.StructQuerySpec.Op havingOp,
                     Object havingValue, Boolean sortDesc) implements LogicalPlan {

        /** CX-C3：五参兼容构造（sortDesc 缺省 null=DESC 旧行为）。 */
        public Aggregate(LogicalPlan in, com.agentic.framework.structquery.model.StructQuerySpec.AggFunc func,
                         String field, List<String> groupBy,
                         com.agentic.framework.structquery.model.StructQuerySpec.Op havingOp,
                         Object havingValue) {
            this(in, func, field, groupBy, havingOp, havingValue, null);
        }
    }

    /** 排序（field 可为 "distance_km"）。 */
    record Sort(LogicalPlan in, List<OrderKey> keys) implements LogicalPlan {}

    /** 截断（hard=false：超限只标 truncated 不截断）。 */
    record Limit(LogicalPlan in, int n, boolean hard) implements LogicalPlan {}

    /** 内存后过滤（SQL 面不可下推的谓词族）。 */
    record PostFilter(LogicalPlan in, List<Predicate> residual) implements LogicalPlan {}

    /** 谓词（field/op/value；op ∈ StructQuerySpec.Op）。 */
    record Predicate(String field, com.agentic.framework.structquery.model.StructQuerySpec.Op op, Object value) {}

    /** 排序键。 */
    record OrderKey(String field, boolean ascending) {}

    /** 距离参考点。 */
    record GeoPoint(double lat, double lng, String refName) {}

    /** 便于测试/调用方按类型取父节点。 */
    static LogicalPlan unwrap(LogicalPlan node) {
        return switch (node) {
            case Scan s -> s;
            case Filter f -> f.in();
            case OrFilter f -> f.in();
            case DistanceFilter f -> f.in();
            case Aggregate a -> a.in();
            case Sort s -> s.in();
            case Limit l -> l.in();
            case PostFilter p -> p.in();
        };
    }

    /** 便于测试遍历计划形状（节点 → 子节点映射，Scan 无子）。 */
    static Map<Class<? extends LogicalPlan>, LogicalPlan> flatten(LogicalPlan root) {
        Map<Class<? extends LogicalPlan>, LogicalPlan> out = new java.util.LinkedHashMap<>();
        LogicalPlan cur = root;
        while (true) {
            out.put(cur.getClass(), cur);
            if (cur instanceof Scan) {
                return out;
            }
            cur = unwrap(cur);
        }
    }

    /** CW-C2b：计划形状视图（各节点类型按类取用；distance_km 保留键常量单源）。 */
    final class PlanShape {

        public static final String DISTANCE_KEY = "distance_km";

        private final LogicalPlan root;

        private PlanShape(LogicalPlan root) {
            this.root = root;
        }

        public static PlanShape of(LogicalPlan root) {
            return new PlanShape(root);
        }

        public LogicalPlan.Limit limit() {
            return root instanceof LogicalPlan.Limit l ? l : null;
        }

        public LogicalPlan.Sort sort() {
            return find(root, LogicalPlan.Sort.class);
        }

        public LogicalPlan.Aggregate aggregate() {
            return find(root, LogicalPlan.Aggregate.class);
        }

        public LogicalPlan.OrFilter orFilter() {
            return find(root, LogicalPlan.OrFilter.class);
        }

        public LogicalPlan.Filter filter() {
            return find(root, LogicalPlan.Filter.class);
        }

        public LogicalPlan.DistanceFilter distanceFilter() {
            return find(root, LogicalPlan.DistanceFilter.class);
        }

        public LogicalPlan.PostFilter postFilter() {
            return find(root, LogicalPlan.PostFilter.class);
        }

        private static <T extends LogicalPlan> T find(LogicalPlan cur, Class<T> type) {
            while (true) {
                if (type.isInstance(cur)) {
                    return type.cast(cur);
                }
                if (cur instanceof Scan) {
                    return null;
                }
                cur = unwrap(cur);
            }
        }
    }
}
