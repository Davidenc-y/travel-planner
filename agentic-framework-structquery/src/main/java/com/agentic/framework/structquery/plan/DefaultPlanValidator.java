package com.agentic.framework.structquery.plan;

import com.agentic.framework.structquery.model.StructQuerySpec;
import com.agentic.framework.structquery.schema.SchemaCatalog;
import com.agentic.framework.structquery.validate.DefaultSpecValidator;

import java.util.ArrayList;
import java.util.List;

import static com.agentic.framework.structquery.plan.LogicalPlan.Aggregate;
import static com.agentic.framework.structquery.plan.LogicalPlan.OrderKey;
import static com.agentic.framework.structquery.plan.LogicalPlan.Scan;
import static com.agentic.framework.structquery.plan.LogicalPlan.Sort;

/**
 * CW-C2a：默认计划校验——只校验计划结构不变量（Aggregate.groupBy 列存在、OrderKey.field 可排序或为 distance_km）。
 * CX 审计修正：Spec 全量校验在执行器入口由 DefaultSpecValidator 完成，本类不持有校验器（原注入字段零引用，注释却称先委托）。
 */
public final class DefaultPlanValidator implements PlanValidator {

    private static final String DISTANCE_KEY = "distance_km";


    public DefaultPlanValidator() {
    }

    @Override
    public void validate(SchemaCatalog catalog, LogicalPlan plan) {
        if (catalog == null || plan == null) {
            throw new IllegalArgumentException("null_catalog_or_plan");
        }
        // 从叶向根收集 Spec（构建面无 Spec 引用——由调用方传入原始 spec；本实现按节点重放）
        // 结构不变量：
        for (LogicalPlan node : collect(plan)) {
            if (node instanceof Aggregate a) {
                if (a.groupBy() != null) {
                    for (String g : a.groupBy()) {
                        requireField(catalog, g, "aggregate.group_by");
                    }
                }
                if (a.havingOp() != null && (a.groupBy() == null || a.groupBy().isEmpty())) {
                    throw new IllegalStateException("having_requires_groupby");
                }
                if (a.field() != null) {
                    requireField(catalog, a.field(), "aggregate.field");
                }
            }

            if (node instanceof Sort s) {
                for (OrderKey k : s.keys()) {
                    if (DISTANCE_KEY.equals(k.field())) {
                        continue;
                    }
                    requireSortable(catalog, k.field(), "sort.field");
                }
            }
        }
        // CX-C3（E5/E6）：聚合+残余谓词不变量——计划链上同时出现 Aggregate 与 PostFilter
        // =当前无法正确执行的查询面 fail-closed 拒绝（上层回退既有链；不再静默返回空）
        List<LogicalPlan> planNodes = collect(plan);
        boolean hasAggregate = planNodes.stream().anyMatch(n -> n instanceof Aggregate);
        boolean hasResidualPostFilter = planNodes.stream().anyMatch(n -> n instanceof LogicalPlan.PostFilter pf && pf.residual() != null && !pf.residual().isEmpty());
        if (hasAggregate && hasResidualPostFilter) {
            throw new IllegalStateException("aggregate_with_residual_predicate");
        }
    }

    private static java.util.List<LogicalPlan> collect(LogicalPlan root) {
        java.util.List<LogicalPlan> out = new java.util.ArrayList<>();
        LogicalPlan cur = root;
        while (true) {
            out.add(cur);
            if (cur instanceof Scan) {
                return out;
            }
            cur = LogicalPlan.unwrap(cur);
        }
    }

    private static void requireField(SchemaCatalog catalog, String field, String path) {
        if (catalog.field(field) == null) {
            throw new IllegalStateException(path + "_unknown_field: " + field);
        }
    }

    private static void requireSortable(SchemaCatalog catalog, String field, String path) {
        if (catalog.field(field) == null && !catalog.sortKeys().contains(field)) {
            throw new IllegalStateException(path + "_not_sortable: " + field);
        }
    }
}
