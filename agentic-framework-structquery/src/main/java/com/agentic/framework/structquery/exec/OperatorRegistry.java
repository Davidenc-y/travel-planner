package com.agentic.framework.structquery.exec;

import com.agentic.framework.structquery.model.StructQuerySpec;
import com.agentic.framework.structquery.schema.SchemaCatalog;

/** CW-C3 → CX-C2：后过滤算子注册表——resolve(FieldSpec, Op) 按字段分发（注册序首个
 *  supports(field, op) 为真者；无 → null）；旧 resolve(String op) 保留=向后兼容（B6/E9 面）。 */
public interface OperatorRegistry {

    void register(String op, PostFilter impl);

    /** 前置注册：同名算子优先于既有注册被解析（替换内建算子的入口）；缺省实现=等价 register。 */
    default void registerFirst(String op, PostFilter impl) {
        register(op, impl);
    }

    /** CX-C2：按字段类型+算子分发（首匹配语义）。 */
    PostFilter resolve(SchemaCatalog.FieldSpec field, StructQuerySpec.Op op);

    PostFilter resolve(String op);
}
