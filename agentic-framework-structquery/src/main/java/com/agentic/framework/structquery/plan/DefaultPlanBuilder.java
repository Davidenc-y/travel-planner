package com.agentic.framework.structquery.plan;

import com.agentic.framework.structquery.model.StructQuerySpec;
import com.agentic.framework.structquery.schema.SchemaCatalog;

import java.util.ArrayList;
import java.util.List;

import static com.agentic.framework.structquery.plan.LogicalPlan.Aggregate;
import static com.agentic.framework.structquery.plan.LogicalPlan.DistanceFilter;
import static com.agentic.framework.structquery.plan.LogicalPlan.Filter;
import static com.agentic.framework.structquery.plan.LogicalPlan.GeoPoint;
import static com.agentic.framework.structquery.plan.LogicalPlan.Limit;
import static com.agentic.framework.structquery.plan.LogicalPlan.OrFilter;
import static com.agentic.framework.structquery.plan.LogicalPlan.OrderKey;
import static com.agentic.framework.structquery.plan.LogicalPlan.Predicate;
import static com.agentic.framework.structquery.plan.LogicalPlan.Scan;
import static com.agentic.framework.structquery.plan.LogicalPlan.Sort;

/**
 * CW-C2a：默认计划构建（形状固定自根向叶）——
 * {@code Limit → Sort → Aggregate → OrFilter → Filter → DistanceFilter → Scan}。
 * 本拍只建计划不接执行器（纯增量，零行为面）。
 */
public final class DefaultPlanBuilder implements PlanBuilder {

    @Override
    public LogicalPlan build(SchemaCatalog catalog, StructQuerySpec spec) {
        if (spec == null) {
            throw new IllegalArgumentException("null_spec");
        }
        LogicalPlan plan = new Scan(catalog != null ? entityOf(catalog) : "default");

        // 距离面（先于谓词：与 SQL 面下推次序一致）
        StructQuerySpec.DistanceClause dist = spec.distance();
        if (dist != null) {
            plan = new DistanceFilter(plan,
                    new GeoPoint(dist.refLat(), dist.refLng(), null),
                    dist.radiusKm(), dist.sortByDistance());
        }

        // AND 谓词
        if (spec.predicates() != null && !spec.predicates().isEmpty()) {
            List<Predicate> conjuncts = new ArrayList<>();
            for (StructQuerySpec.Predicate p : spec.predicates()) {
                conjuncts.add(new Predicate(p.field(), p.op(), p.value()));
            }
            plan = new Filter(plan, List.copyOf(conjuncts));
        }

        // OR 组
        if (spec.orGroups() != null && !spec.orGroups().isEmpty()) {
            List<List<Predicate>> groups = new ArrayList<>();
            for (List<StructQuerySpec.Predicate> g : spec.orGroups()) {
                List<Predicate> pg = new ArrayList<>();
                for (StructQuerySpec.Predicate p : g) {
                    pg.add(new Predicate(p.field(), p.op(), p.value()));
                }
                groups.add(List.copyOf(pg));
            }
            plan = new OrFilter(plan, List.copyOf(groups));
        }

        // 聚合
        StructQuerySpec.Aggregate agg = spec.aggregate();
        if (agg != null) {
            plan = new Aggregate(plan, agg.func(), agg.field(),
                    agg.groupBy() == null ? List.of() : List.of(agg.groupBy()),
                    agg.havingOp(), agg.havingValue(), spec.sortDesc());   // CX-C3
        }

        // 排序（sortBy 或 sortByDistance）
        boolean sortByDistance = dist != null && dist.sortByDistance();
        if (spec.sortBy() != null || sortByDistance) {
            List<OrderKey> keys = new ArrayList<>();
            if (spec.sortBy() != null) {
                boolean asc;
                if (spec.sortDesc() != null) {
                    asc = !spec.sortDesc();
                } else {
                    var fs = catalog == null ? null : catalog.field(spec.sortBy());
                    asc = fs == null ? true : "asc".equalsIgnoreCase(fs.sortDirection());
                }
                keys.add(new OrderKey(spec.sortBy(), asc));
            }
            if (sortByDistance) {
                keys.add(new OrderKey("distance_km", true));
            }
            plan = new Sort(plan, List.copyOf(keys));
        }

        // 截断（topN 或 0；hard=true）
        int n = spec.topN() == null ? 0 : spec.topN();
        plan = new Limit(plan, n, true);
        return plan;
    }

    /** catalog 无 entity 声明面（当前接口面）——实体名由调用方 spec 上下文承载（缺省 default）。 */
    private static String entityOf(SchemaCatalog catalog) {
        return "default";
    }
}
