package com.agentic.framework.structquery.exec;

/** CW-C3：后过滤算子注册表（按算子名解析 PostFilter 实现）。 */
public interface OperatorRegistry {

    void register(String op, PostFilter impl);

    PostFilter resolve(String op);
}
