package com.agentic.framework.structquery.plan;

import com.agentic.framework.structquery.schema.SchemaCatalog;

import java.util.ArrayList;
import java.util.List;

/**
 * CW-C3：默认下推决策优化器——对 Filter 的每个谓词查 FieldSpec.capabilities[op]：
 * 若声明 sql=false && memory=true → 移入 PostFilter.residual；
 * 未声明 capabilities（空 Map）→ 全部保留在 SQL 下推（旧行为字节不变）。
 */
public final class DefaultPlanOptimizer implements PlanOptimizer {

    @Override
    public LogicalPlan optimize(SchemaCatalog catalog, LogicalPlan plan) {
        if (catalog == null || plan == null) {
            return plan;
        }
        List<LogicalPlan.Predicate> residual = new ArrayList<>();
        LogicalPlan rewritten = rewrite(catalog, plan, residual);
        if (residual.isEmpty()) {
            return rewritten;
        }
        return new LogicalPlan.PostFilter(rewritten, List.copyOf(residual));
    }

    private LogicalPlan rewrite(SchemaCatalog catalog, LogicalPlan node, List<LogicalPlan.Predicate> residual) {
        return switch (node) {
            case LogicalPlan.Scan s -> s;
            case LogicalPlan.DistanceFilter df ->
                    new LogicalPlan.DistanceFilter(rewrite(catalog, df.in(), residual),
                            df.ref(), df.radiusKm(), df.sortByDistance());
            case LogicalPlan.Filter f -> {
                LogicalPlan in = rewrite(catalog, f.in(), residual);
                List<LogicalPlan.Predicate> pushdown = new ArrayList<>();
                for (LogicalPlan.Predicate p : f.conjuncts()) {
                    if (isMemoryOnly(catalog, p)) {
                        residual.add(p);
                    } else {
                        pushdown.add(p);
                    }
                }
                yield pushdown.isEmpty() ? in : new LogicalPlan.Filter(in, List.copyOf(pushdown));
            }
            case LogicalPlan.OrFilter or ->
                    new LogicalPlan.OrFilter(rewrite(catalog, or.in(), residual), or.groups());
            case LogicalPlan.Aggregate a ->
                    new LogicalPlan.Aggregate(rewrite(catalog, a.in(), residual),
                            a.func(), a.field(), a.groupBy(), a.havingOp(), a.havingValue(), a.sortDesc());
            case LogicalPlan.Sort s ->
                    new LogicalPlan.Sort(rewrite(catalog, s.in(), residual), s.keys());
            case LogicalPlan.Limit l ->
                    new LogicalPlan.Limit(rewrite(catalog, l.in(), residual), l.n(), l.hard());
            case LogicalPlan.PostFilter pf ->
                    new LogicalPlan.PostFilter(rewrite(catalog, pf.in(), residual), pf.residual());
        };
    }

    private static boolean isMemoryOnly(SchemaCatalog catalog, LogicalPlan.Predicate p) {
        SchemaCatalog.FieldSpec fs = catalog.field(p.field());
        if (fs == null || fs.capabilities() == null || fs.capabilities().isEmpty()) {
            return false;
        }
        SchemaCatalog.OpCapability cap = fs.capabilities().get(p.op().name());
        return cap != null && !cap.sql() && cap.memory();
    }
}
