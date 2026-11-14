package com.agentic.framework.core.namespace;

/**
 * CN-F8：ns 键名常量单源（core 面唯一键名持有者——@Value 占位符默认值删除后，
 * 消费面经本常量引用键名；桥 NamespaceBridgePostProcessor 保证 Environment 必有值）。
 */
public final class AgenticNamespaceKeys {

    public static final String NAMESPACE_KEY = "agentic.namespace";

    private AgenticNamespaceKeys() {
    }
}
