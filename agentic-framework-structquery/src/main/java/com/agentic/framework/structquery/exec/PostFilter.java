package com.agentic.framework.structquery.exec;

import com.agentic.framework.structquery.model.StructQuerySpec;
import com.agentic.framework.structquery.plan.LogicalPlan;
import com.agentic.framework.structquery.schema.SchemaCatalog;

import java.util.List;
import java.util.Map;

/** CW-C3：后过滤算子端口——按 (字段类型, 算子) 注册；SQL 不可表达的语义在此落地。 */
public interface PostFilter {

    boolean supports(SchemaCatalog.FieldSpec field, StructQuerySpec.Op op);

    /** CX-C1：apply 携带 FieldSpec——后过滤声明（列名/格式参数）经 schema 传入，框架零业务字面量。 */
    List<Map<String, Object>> apply(List<Map<String, Object>> rows, LogicalPlan.Predicate predicate,
                                    SchemaCatalog.FieldSpec field);
}
