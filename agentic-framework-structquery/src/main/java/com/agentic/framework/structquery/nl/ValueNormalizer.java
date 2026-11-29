package com.agentic.framework.structquery.nl;

/** 值归一 SPI（业务实现：别名→规范名）。CV-C6a（op1）。 */
public interface ValueNormalizer {

    Object normalize(String entity, String field, Object value);

    default boolean supports(String entity, String field) {
        return true;
    }
}
